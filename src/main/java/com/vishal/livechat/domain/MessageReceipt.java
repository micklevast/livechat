package com.vishal.livechat.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** What one recipient has done with one message: received it (delivered) and/or viewed it (seen). */
@Entity
@Table(name = "message_receipt")
public class MessageReceipt {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "message_id", nullable = false)
    private Long messageId;

    /** Lower-case username of the recipient. */
    @Column(nullable = false, length = 20)
    private String username;

    @Column(name = "delivered_at")
    private Instant deliveredAt;

    @Column(name = "seen_at")
    private Instant seenAt;

    protected MessageReceipt() {
    }

    public MessageReceipt(Long messageId, String username) {
        this.messageId = messageId;
        this.username = username;
    }

    public Long getId() {
        return id;
    }

    public Long getMessageId() {
        return messageId;
    }

    public String getUsername() {
        return username;
    }

    public Instant getDeliveredAt() {
        return deliveredAt;
    }

    public Instant getSeenAt() {
        return seenAt;
    }

    public void markDelivered(Instant when) {
        if (deliveredAt == null) {
            deliveredAt = when;
        }
    }

    /** Seeing a message also means it was delivered. */
    public void markSeen(Instant when) {
        markDelivered(when);
        if (seenAt == null) {
            seenAt = when;
        }
    }
}
