package com.vishal.livechat.service;

import org.springframework.http.HttpStatus;

/**
 * One business-rule exception for both channels. REST turns it into an HTTP error
 * (ProblemDetail); STOMP sends it to the user's private /user/queue/errors destination.
 */
public class ChatException extends RuntimeException {

    private final String code;
    private final HttpStatus status;

    public ChatException(String code, String message, HttpStatus status) {
        super(message);
        this.code = code;
        this.status = status;
    }

    public String getCode() {
        return code;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public static ChatException badRequest(String code, String message) {
        return new ChatException(code, message, HttpStatus.BAD_REQUEST);
    }

    public static ChatException unauthorized(String message) {
        return new ChatException("UNAUTHORIZED", message, HttpStatus.UNAUTHORIZED);
    }

    /** Same answer for "no such user" and "wrong password", so attackers cannot find valid usernames. */
    public static ChatException invalidCredentials() {
        return new ChatException("INVALID_CREDENTIALS", "Invalid username or password", HttpStatus.UNAUTHORIZED);
    }

    public static ChatException forbidden(String code, String message) {
        return new ChatException(code, message, HttpStatus.FORBIDDEN);
    }

    public static ChatException notFound(String code, String message) {
        return new ChatException(code, message, HttpStatus.NOT_FOUND);
    }

    public static ChatException conflict(String code, String message) {
        return new ChatException(code, message, HttpStatus.CONFLICT);
    }

    public static ChatException tooMany(String message) {
        return new ChatException("RATE_LIMITED", message, HttpStatus.TOO_MANY_REQUESTS);
    }
}
