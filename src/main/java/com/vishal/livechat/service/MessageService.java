package com.vishal.livechat.service;

import com.vishal.livechat.domain.ChatMessage;
import com.vishal.livechat.dto.Dtos.MessageResponse;
import com.vishal.livechat.repo.MessageRepository;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Validates, rate-limits, persists and reads chat messages. */
@Service
public class MessageService {

    private final MessageRepository messages;
    private final RoomService rooms;
    private final RateLimiter rateLimiter;
    private final int maxLength;
    private final int historyDefault;
    private final int historyMax;

    public MessageService(MessageRepository messages, RoomService rooms, RateLimiter rateLimiter,
                          @Value("${livechat.limits.max-message-length}") int maxLength,
                          @Value("${livechat.limits.history-default}") int historyDefault,
                          @Value("${livechat.limits.history-max}") int historyMax) {
        this.messages = messages;
        this.rooms = rooms;
        this.rateLimiter = rateLimiter;
        this.maxLength = maxLength;
        this.historyDefault = historyDefault;
        this.historyMax = historyMax;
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

    @Transactional
    public MessageResponse post(Long roomId, String sender, String text) {
        rooms.requireRoom(roomId);
        String cleaned = validateOutgoing(sender, text);
        ChatMessage saved = messages.save(new ChatMessage(roomId, sender, cleaned));
        return toResponse(saved);
    }

    /** Last N messages of a room, oldest first (the order a chat window shows them). */
    @Transactional(readOnly = true)
    public List<MessageResponse> history(Long roomId, Integer limit) {
        rooms.requireRoom(roomId);
        int size = limit == null ? historyDefault : Math.max(1, Math.min(limit, historyMax));
        List<MessageResponse> newestFirst = new ArrayList<>(
                messages.findByRoomIdOrderBySentAtDescIdDesc(roomId, PageRequest.of(0, size)).stream()
                        .map(MessageService::toResponse)
                        .toList());
        Collections.reverse(newestFirst);
        return newestFirst;
    }

    private static MessageResponse toResponse(ChatMessage m) {
        return new MessageResponse(m.getId(), m.getRoomId(), m.getSender(), m.getText(), m.getSentAt().toString());
    }
}
