package com.vishal.livechat.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * All request/response shapes in one file. Java records are immutable data carriers
 * (like C# records): constructor, accessors, equals, hashCode and toString are generated.
 * Jackson converts them to and from JSON automatically.
 */
public final class Dtos {

    private Dtos() {
    }

    public static final String USERNAME_REGEX = "^[A-Za-z0-9_]{2,20}$";
    public static final String ROOM_NAME_REGEX = "^[A-Za-z0-9_-]{2,30}$";

    // ---- REST requests ----
    /** Passwords are never trimmed or logged. 8 to 72 characters (BCrypt only uses the first 72 bytes). */
    public record RegisterRequest(
            @NotBlank @Pattern(regexp = USERNAME_REGEX, message = "2-20 letters, digits or _") String username,
            @NotBlank @Size(min = 8, max = 72, message = "must be 8 to 72 characters") String password) {
    }

    public record LoginRequest(
            @NotBlank @Pattern(regexp = USERNAME_REGEX, message = "2-20 letters, digits or _") String username,
            @NotBlank @Size(max = 72, message = "must be at most 72 characters") String password) {
    }

    /** visibility is optional: PUBLIC (default) or PRIVATE. */
    public record CreateRoomRequest(
            @NotBlank @Pattern(regexp = ROOM_NAME_REGEX, message = "2-30 letters, digits, - or _") String name,
            @Pattern(regexp = "PUBLIC|PRIVATE", message = "PUBLIC or PRIVATE") String visibility) {
    }

    public record AddMemberRequest(
            @NotBlank @Pattern(regexp = USERNAME_REGEX, message = "2-20 letters, digits or _") String username) {
    }

    // ---- REST responses ----
    /** recoveryCode is set only when an account has just been created: the one and only time it is shown. */
    public record LoginResponse(String token, String username, String recoveryCode) {
        public LoginResponse(String token, String username) {
            this(token, username, null);
        }
    }

    /** Forgot password: prove ownership with the recovery code, then choose a new password. */
    public record ResetPasswordRequest(
            @NotBlank @Pattern(regexp = USERNAME_REGEX, message = "2-20 letters, digits or _") String username,
            @NotBlank @Size(max = 40) String recoveryCode,
            @NotBlank @Size(min = 8, max = 72, message = "must be 8 to 72 characters") String newPassword) {
    }

    /** A site admin asks for a temporary password for someone who cannot log in. */
    public record AdminResetRequest(
            @NotBlank @Pattern(regexp = USERNAME_REGEX, message = "2-20 letters, digits or _") String username) {
    }

    /** Shown once to the admin, who passes it on; the person should change it right after logging in. */
    public record TempPasswordResponse(String temporaryPassword) {
    }

    public record ChangePasswordRequest(
            @NotBlank @Size(max = 72) String currentPassword,
            @NotBlank @Size(min = 8, max = 72, message = "must be 8 to 72 characters") String newPassword) {
    }

    /** Who am I, and may I use the site-admin tools. */
    public record MeResponse(String username, boolean siteAdmin) {
    }

    /** A new recovery code is issued after a reset or on request; shown once. */
    public record RecoveryCodeResponse(String recoveryCode) {
    }

    /** Re-enter your password to get a new recovery code (for accounts that have none yet, or lost it). */
    public record PasswordConfirmRequest(@NotBlank @Size(max = 72) String password) {
    }

    /**
     * member = the asking user has joined this channel (it shows in their sidebar).
     * role = OWNER, ADMIN or MEMBER for the asking user (null if they have not joined).
     * admin = the asking user may moderate it (owner, admin, or a site admin in a public channel).
     */
    public record RoomResponse(Long id, String name, int online, String visibility, String owner, boolean member,
                               String role, boolean admin, int unread) {
    }

    /**
     * Sent to a channel's activity topic whenever someone posts: who and which message, never the text.
     * Members' pages use it to count unread messages and to show notifications for channels they are not viewing.
     */
    public record ActivityEvent(Long roomId, Long messageId, String sender) {
    }

    public record MemberResponse(String username, String role) {
    }

    /** Sent to a channel's roles topic when somebody is promoted or demoted. */
    public record RoleEvent(Long roomId, String username, String role) {
    }

    /** type is DELETED when a channel has been removed. Carries no message content. */
    public record RoomEvent(String type, Long roomId, String name, String by) {
    }

    public record EditMessageRequest(
            @NotBlank @Size(max = 500, message = "must be at most 500 characters") String text) {
    }

    // ---- STOMP payloads from the client ----
    public record SendMessageRequest(String text) {
    }

    public record PrivateMessageRequest(String to, String text) {
    }

    // ---- STOMP payloads to clients (sentAt is an ISO-8601 string, easy for JavaScript) ----
    /**
     * status is SENT, DELIVERED or SEEN and only filled in for the reader's OWN messages (null for
     * other people's); seenBy lists who has seen it, again only for the sender.
     */
    public record MessageResponse(Long id, Long roomId, String sender, String text, String sentAt,
                                  String status, List<String> seenBy,
                                  boolean edited, boolean deleted, String deletedBy) {
    }

    // ---- receipts ("ticks") ----
    public record DeliveredRequest(List<Long> messageIds) {
    }

    public record SeenRequest(Long upToMessageId) {
    }

    public record ReceiptUpdate(Long messageId, String status, List<String> seenBy) {
    }

    public record ReceiptEvent(Long roomId, List<ReceiptUpdate> updates) {
    }

    public record PresenceEvent(String type, Long roomId, String user, List<String> onlineUsers) {
    }

    public record TypingEvent(Long roomId, String user) {
    }

    public record PrivateMessageResponse(String from, String to, String text, String sentAt) {
    }

    public record ErrorResponse(String code, String message) {
    }
}
