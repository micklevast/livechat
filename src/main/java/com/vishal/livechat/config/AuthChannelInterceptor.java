package com.vishal.livechat.config;

import com.vishal.livechat.service.PresenceService;
import com.vishal.livechat.service.RoomService;
import com.vishal.livechat.service.TokenService;
import java.security.Principal;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.stereotype.Component;

/**
 * Runs on every inbound STOMP frame (like ASP.NET middleware, but for the message channel).
 *  - CONNECT: validates the JWT from the "Authorization" header, rejects duplicate usernames and
 *    attaches the user to the session. Browsers cannot set headers on a raw WebSocket handshake,
 *    so the token travels in the STOMP CONNECT frame instead.
 *  - SUBSCRIBE: only allows known destinations, and only lets members read a private room's topics.
 *    Without this, anyone could subscribe to any room's messages.
 */
@Component
public class AuthChannelInterceptor implements ChannelInterceptor {

    private static final Pattern ROOM_TOPIC = Pattern.compile("^/topic/room\\.(\\d{1,18})\\.(messages|presence|typing|roles)$");
    private static final Set<String> OTHER_ALLOWED = Set.of(
            "/topic/rooms", "/user/queue/errors", "/user/queue/private", "/user/queue/rooms", "/user/queue/receipts",
            "/user/queue/activity");

    private final TokenService tokens;
    private final PresenceService presence;
    private final RoomService rooms;

    public AuthChannelInterceptor(TokenService tokens, PresenceService presence, RoomService rooms) {
        this.tokens = tokens;
        this.presence = presence;
        this.rooms = rooms;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null) {
            return message;
        }
        if (StompCommand.CONNECT.equals(accessor.getCommand())) {
            String token = TokenService.bearer(accessor.getFirstNativeHeader("Authorization"));
            String username = tokens.verify(token)
                    .orElseThrow(() -> new MessagingException("UNAUTHORIZED: missing or invalid token"));
            if (!presence.registerSession(accessor.getSessionId(), username)) {
                throw new MessagingException("TOO_MANY_SESSIONS: this account already has the maximum number of open tabs or devices");
            }
            accessor.setUser(new StompPrincipal(username));
        } else if (StompCommand.SUBSCRIBE.equals(accessor.getCommand())) {
            authorizeSubscription(accessor.getDestination(), accessor.getUser());
        }
        return message;
    }

    private void authorizeSubscription(String destination, Principal user) {
        if (user == null) {
            throw new MessagingException("UNAUTHORIZED: connect first");
        }
        if (destination == null) {
            throw new MessagingException("FORBIDDEN: a destination is required");
        }
        Matcher room = ROOM_TOPIC.matcher(destination);
        if (room.matches()) {
            long roomId = Long.parseLong(room.group(1));
            if (!rooms.canAccess(roomId, user.getName())) {
                // Same answer as "no such room": do not reveal that a private room exists.
                throw new MessagingException("ROOM_NOT_FOUND: Room " + roomId + " does not exist");
            }
            return;
        }
        if (!OTHER_ALLOWED.contains(destination)) {
            throw new MessagingException("FORBIDDEN: subscribing to " + destination + " is not allowed");
        }
    }
}
