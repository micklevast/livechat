package com.vishal.livechat.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** One persisted chat message. The column is called "body" because "text" is a SQL type name. */
@Entity
@Table(name = "chat_message")
public class ChatMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "room_id", nullable = false)
    private Long roomId;

    @Column(nullable = false, length = 20)
    private String sender;

    @Column(name = "body", nullable = false, length = 500)
    private String text;

    @Column(name = "sent_at", nullable = false)
    private Instant sentAt;

    @Column(name = "edited_at")
    private Instant editedAt;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    /** Who removed the message: the author, or an admin. Null while the message exists. */
    @Column(name = "deleted_by", length = 20)
    private String deletedBy;

    protected ChatMessage() {
    }

    public ChatMessage(Long roomId, String sender, String text) {
        this.roomId = roomId;
        this.sender = sender;
        this.text = text;
        this.sentAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public Long getRoomId() {
        return roomId;
    }

    public String getSender() {
        return sender;
    }

    public String getText() {
        return text;
    }

    public Instant getSentAt() {
        return sentAt;
    }

    public Instant getEditedAt() {
        return editedAt;
    }

    public Instant getDeletedAt() {
        return deletedAt;
    }

    public String getDeletedBy() {
        return deletedBy;
    }

    public boolean isDeleted() {
        return deletedAt != null;
    }

    public void edit(String newText, Instant when) {
        this.text = newText;
        this.editedAt = when;
    }

    /** Soft delete: the text is erased from the database, the row stays. */
    public void markDeleted(String by, Instant when) {
        this.text = "";
        this.deletedAt = when;
        this.deletedBy = by;
    }

    /** For tests only: pretend the message was sent at another time. */
    public void backdateTo(Instant when) {
        this.sentAt = when;
    }
}
