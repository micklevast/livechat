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
    public record LoginResponse(String token, String username) {
    }

    /** member = the asking user has joined this channel (it shows in their sidebar). */
    public record RoomResponse(Long id, String name, int online, String visibility, String owner, boolean member) {
    }

    // ---- STOMP payloads from the client ----
    public record SendMessageRequest(String text) {
    }

    public record PrivateMessageRequest(String to, String text) {
    }

    // ---- STOMP payloads to clients (sentAt is an ISO-8601 string, easy for JavaScript) ----
    public record MessageResponse(Long id, Long roomId, String sender, String text, String sentAt) {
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
