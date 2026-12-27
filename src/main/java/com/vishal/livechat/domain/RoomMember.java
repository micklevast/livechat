package com.vishal.livechat.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** "This user has joined this channel (or was invited to it)", and their role there. Usernames are lower-case. */
@Entity
@Table(name = "room_member")
public class RoomMember {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "room_id", nullable = false)
    private Long roomId;

    @Column(nullable = false, length = 20)
    private String username;

    @Enumerated(EnumType.STRING)
    @Column(name = "member_role", nullable = false, length = 10)
    private RoomRole role = RoomRole.MEMBER;

    /** The newest message id this member has read in the channel. Unread = later messages from other people. */
    @Column(name = "last_read_message_id")
    private Long lastReadMessageId;

    protected RoomMember() {
    }

    public RoomMember(Long roomId, String username) {
        this.roomId = roomId;
        this.username = username;
    }

    public static RoomMember admin(Long roomId, String username) {
        RoomMember member = new RoomMember(roomId, username);
        member.role = RoomRole.ADMIN;
        return member;
    }

    public Long getId() {
        return id;
    }

    public Long getRoomId() {
        return roomId;
    }

    public String getUsername() {
        return username;
    }

    public RoomRole getRole() {
        return role;
    }

    public void setRole(RoomRole role) {
        this.role = role;
    }

    public Long getLastReadMessageId() {
        return lastReadMessageId;
    }

    public void setLastReadMessageId(Long lastReadMessageId) {
        this.lastReadMessageId = lastReadMessageId;
    }
}
