package com.vishal.livechat.service;

import com.vishal.livechat.domain.ChatMessage;
import com.vishal.livechat.domain.MessageReceipt;
import com.vishal.livechat.dto.Dtos.ReceiptUpdate;
import com.vishal.livechat.repo.MessageReceiptRepository;
import com.vishal.livechat.repo.MessageRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Records "delivered" and "seen" for messages and reports what changed, so the sender's ticks can
 * update. Nothing here is announced to the whole room: the controller sends each update only to the
 * person who wrote that message.
 */
@Service
public class ReceiptService {

    private static final int MAX_IDS_PER_REQUEST = 100;
    private static final int MAX_SEEN_PER_REQUEST = 200;

    /** An update plus the author of the message, so it can be routed to them. */
    public record Notice(String sender, ReceiptUpdate update) {
    }

    private final MessageRepository messages;
    private final MessageReceiptRepository receipts;

    public ReceiptService(MessageRepository messages, MessageReceiptRepository receipts) {
        this.messages = messages;
        this.receipts = receipts;
    }

    /** This user's browser received these messages. Their own messages are ignored. */
    @Transactional
    public List<Notice> markDelivered(Long roomId, String username, List<Long> messageIds) {
        if (messageIds == null || messageIds.isEmpty()) {
            return List.of();
        }
        List<Long> ids = messageIds.stream().filter(java.util.Objects::nonNull).distinct()
                .limit(MAX_IDS_PER_REQUEST).toList();
        List<ChatMessage> others = messages.findByIdInAndRoomId(ids, roomId).stream()
                .filter(m -> !m.getSender().equalsIgnoreCase(username))
                .toList();
        return apply(others, lower(username), false);
    }

    /** This user has viewed everything in the room up to and including this message id. */
    @Transactional
    public List<Notice> markSeen(Long roomId, String username, Long upToMessageId) {
        if (upToMessageId == null) {
            return List.of();
        }
        List<ChatMessage> unseen = messages.findUnseen(roomId, upToMessageId, lower(username),
                PageRequest.of(0, MAX_SEEN_PER_REQUEST));
        return apply(unseen, lower(username), true);
    }

    private List<Notice> apply(List<ChatMessage> candidates, String user, boolean seen) {
        if (candidates.isEmpty()) {
            return List.of();
        }
        List<Long> ids = candidates.stream().map(ChatMessage::getId).toList();
        Map<Long, MessageReceipt> mine = receipts.findByMessageIdIn(ids).stream()
                .filter(r -> r.getUsername().equals(user))
                .collect(Collectors.toMap(MessageReceipt::getMessageId, Function.identity()));

        Instant now = Instant.now();
        List<ChatMessage> changed = new ArrayList<>();
        for (ChatMessage message : candidates) {
            MessageReceipt receipt = mine.get(message.getId());
            boolean isNew = receipt == null;
            if (isNew) {
                receipt = new MessageReceipt(message.getId(), user);
            }
            boolean before = receipt.getDeliveredAt() != null;
            boolean beforeSeen = receipt.getSeenAt() != null;
            if (seen) {
                receipt.markSeen(now);
            } else {
                receipt.markDelivered(now);
            }
            boolean modified = isNew || (receipt.getDeliveredAt() != null) != before
                    || (receipt.getSeenAt() != null) != beforeSeen;
            if (modified) {
                receipts.save(receipt);
                changed.add(message);
            }
        }
        return summarise(changed);
    }

    private List<Notice> summarise(List<ChatMessage> changed) {
        if (changed.isEmpty()) {
            return List.of();
        }
        Map<Long, List<MessageReceipt>> byMessage = receipts
                .findByMessageIdIn(changed.stream().map(ChatMessage::getId).toList()).stream()
                .collect(Collectors.groupingBy(MessageReceipt::getMessageId));
        return changed.stream().map(message -> {
            List<MessageReceipt> all = byMessage.getOrDefault(message.getId(), List.of());
            return new Notice(message.getSender(),
                    new ReceiptUpdate(message.getId(), ReceiptStatus.of(all), ReceiptStatus.seenBy(all)));
        }).toList();
    }

    private static String lower(String username) {
        return username.toLowerCase(Locale.ROOT);
    }
}
