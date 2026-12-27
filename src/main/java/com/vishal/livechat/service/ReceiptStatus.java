package com.vishal.livechat.service;

import com.vishal.livechat.domain.MessageReceipt;
import java.util.Collection;
import java.util.List;

/**
 * Turns the receipts of one message into the status the sender sees:
 * SENT (saved), DELIVERED (at least one other person's browser received it),
 * SEEN (at least one other person viewed it).
 */
public final class ReceiptStatus {

    public static final String SENT = "SENT";
    public static final String DELIVERED = "DELIVERED";
    public static final String SEEN = "SEEN";

    private ReceiptStatus() {
    }

    public static String of(Collection<MessageReceipt> receipts) {
        if (receipts.stream().anyMatch(r -> r.getSeenAt() != null)) {
            return SEEN;
        }
        if (receipts.stream().anyMatch(r -> r.getDeliveredAt() != null)) {
            return DELIVERED;
        }
        return SENT;
    }

    /** Usernames (lower-case, sorted) of everyone who has seen the message. */
    public static List<String> seenBy(Collection<MessageReceipt> receipts) {
        return receipts.stream()
                .filter(r -> r.getSeenAt() != null)
                .map(MessageReceipt::getUsername)
                .sorted()
                .toList();
    }
}
