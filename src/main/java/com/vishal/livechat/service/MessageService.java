package com.vishal.livechat.service;

import com.vishal.livechat.domain.ChatMessage;
import com.vishal.livechat.domain.MessageReceipt;
import com.vishal.livechat.domain.Room;
import com.vishal.livechat.dto.Dtos.MessageResponse;
import com.vishal.livechat.repo.MessageReceiptRepository;
import com.vishal.livechat.repo.MessageRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Validates, rate-limits, persists, edits, deletes and reads chat messages. */
@Service
public class MessageService {

    private final MessageRepository messages;
    private final MessageReceiptRepository receipts;
    private final RoomService rooms;
    private final RoomPermissions permissions;
    private final RateLimiter rateLimiter;
    private final UndoBackupService undo;
    private final int maxLength;
    private final int historyDefault;
    private final int historyMax;
    private final Duration editWindow;

    public MessageService(MessageRepository messages, MessageReceiptRepository receipts, RoomService rooms,
                          RoomPermissions permissions, RateLimiter rateLimiter, UndoBackupService undo,
                          @Value("${livechat.limits.max-message-length}") int maxLength,
                          @Value("${livechat.limits.history-default}") int historyDefault,
                          @Value("${livechat.limits.history-max}") int historyMax,
                          @Value("${livechat.limits.edit-window-minutes}") long editWindowMinutes) {
        this.messages = messages;
        this.receipts = receipts;
        this.rooms = rooms;
        this.permissions = permissions;
        this.rateLimiter = rateLimiter;
        this.undo = undo;
        this.maxLength = maxLength;
        this.historyDefault = historyDefault;
        this.historyMax = historyMax;
        this.editWindow = Duration.ofMinutes(editWindowMinutes);
    }

    /** Validates the text and enforces the per-user rate limit. Returns the cleaned text. */
    public String validateOutgoing(String sender, String text) {
        String cleaned = text == null ? "" : text.strip();
        if (cleaned.isEmpty()) {
            throw ChatException.badRequest("EMPTY_MESSAGE", "Message cannot be empty");
        }
        if (cleaned.length() > maxLength) {
            throw ChatException.badRequest("MESSAGE_TOO_LONG", "Message is longer than " + maxLength + " characters");
        }
        if (!rateLimiter.tryAcquire(sender)) {
            throw ChatException.tooMany("You are sending messages too fast");
        }
        return cleaned;
    }

    /** Saves a new message. The returned status is SENT: nobody else has received it yet. */
    @Transactional
    public MessageResponse post(Long roomId, String sender, String text) {
        rooms.requireRoom(roomId);
        String cleaned = validateOutgoing(sender, text);
        ChatMessage saved = messages.save(new ChatMessage(roomId, sender, cleaned));
        return toResponse(saved, List.of(), true);
    }

    /**
     * Changes the text of your own message, within the edit window (default 15 minutes). The result
     * carries no receipt information, because it is broadcast to the whole channel.
     */
    @Transactional
    public MessageResponse edit(Long roomId, Long messageId, String actor, String newText) {
        rooms.requireAccessible(roomId, actor);
        ChatMessage message = find(roomId, messageId);
        if (message.isDeleted()) {
            throw ChatException.badRequest("MESSAGE_DELETED", "That message was deleted");
        }
        if (!message.getSender().equalsIgnoreCase(actor)) {
            throw ChatException.forbidden("NOT_AUTHOR", "You can only edit your own messages");
        }
        if (Duration.between(message.getSentAt(), Instant.now()).compareTo(editWindow) > 0) {
            throw ChatException.badRequest("EDIT_WINDOW_PASSED",
                    "Messages can only be edited for " + editWindow.toMinutes() + " minutes after sending");
        }
        String cleaned = validateOutgoing(actor, newText);
        if (!cleaned.equals(message.getText())) {
            message.edit(cleaned, Instant.now());
            messages.save(message);
        }
        return toResponse(message, List.of(), false);
    }

    /**
     * Deletes a message: the author may delete their own at any time, and a channel admin may delete
     * anyone's. The text is erased from the database; the row stays so ordering and receipts keep working.
     * Deleting twice is harmless.
     */
    @Transactional
    public MessageResponse delete(Long roomId, Long messageId, String actor) {
        Room room = rooms.requireAccessible(roomId, actor);
        ChatMessage message = find(roomId, messageId);
        boolean author = message.getSender().equalsIgnoreCase(actor);
        if (!author && !permissions.isAdmin(room, actor)) {
            throw ChatException.forbidden("NOT_ALLOWED", "Only the author or a channel admin can delete a message");
        }
        if (!message.isDeleted()) {
            message.markDeleted(actor, Instant.now());
            messages.save(message);
            undo.noteDeletion();
        }
        return toResponse(message, List.of(), false);
    }

    /**
     * Brings back a message you just deleted. Only the person who deleted it may, and only within the
     * undo window (default 60 seconds); after that the text is gone for good.
     */
    @Transactional
    public MessageResponse restore(Long roomId, Long messageId, String actor) {
        rooms.requireAccessible(roomId, actor);
        ChatMessage message = find(roomId, messageId);
        if (!message.isDeleted() || !message.canRestore()
                || Duration.between(message.getDeletedAt(), Instant.now()).compareTo(undo.window()) > 0) {
            throw ChatException.badRequest("UNDO_EXPIRED", "That message can no longer be restored");
        }
        if (message.getDeletedBy() == null || !message.getDeletedBy().equalsIgnoreCase(actor)) {
            throw ChatException.forbidden("NOT_DELETER", "Only the person who deleted a message can undo it");
        }
        message.restore();
        messages.save(message);
        return toResponse(message, List.of(), message.getSender().equalsIgnoreCase(actor));
    }

    /**
     * Last N messages of a room, oldest first (the order a chat window shows them). For the viewer's
     * OWN messages the response carries the tick status and who has seen it; other people's messages
     * carry no receipt information.
     */
    @Transactional(readOnly = true)
    public List<MessageResponse> history(Long roomId, Integer limit, String viewer) {
        rooms.requireRoom(roomId);
        int size = limit == null ? historyDefault : Math.max(1, Math.min(limit, historyMax));
        List<ChatMessage> newestFirst = new ArrayList<>(
                messages.findByRoomIdOrderBySentAtDescIdDesc(roomId, PageRequest.of(0, size)));

        List<Long> ownIds = viewer == null ? List.of() : newestFirst.stream()
                .filter(m -> m.getSender().equalsIgnoreCase(viewer))
                .map(ChatMessage::getId)
                .toList();
        Map<Long, List<MessageReceipt>> receiptsByMessage = ownIds.isEmpty() ? Map.of()
                : receipts.findByMessageIdIn(ownIds).stream().collect(Collectors.groupingBy(MessageReceipt::getMessageId));

        List<MessageResponse> result = new ArrayList<>(newestFirst.stream().map(m -> {
            boolean own = viewer != null && m.getSender().equalsIgnoreCase(viewer);
            return toResponse(m, receiptsByMessage.getOrDefault(m.getId(), List.of()), own);
        }).toList());
        Collections.reverse(result);
        return result;
    }

    private ChatMessage find(Long roomId, Long messageId) {
        return messages.findByIdAndRoomId(messageId, roomId)
                .orElseThrow(() -> ChatException.notFound("MESSAGE_NOT_FOUND", "That message does not exist"));
    }

    private static MessageResponse toResponse(ChatMessage m, List<MessageReceipt> receipts, boolean own) {
        return new MessageResponse(m.getId(), m.getRoomId(), m.getSender(), m.getText(), m.getSentAt().toString(),
                own ? ReceiptStatus.of(receipts) : null,
                own ? ReceiptStatus.seenBy(receipts) : List.of(),
                m.getEditedAt() != null, m.isDeleted(), m.getDeletedBy());
    }
}
