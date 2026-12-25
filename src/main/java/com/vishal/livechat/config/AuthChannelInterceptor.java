package com.vishal.livechat.config;

import com.vishal.livechat.service.PresenceService;
import com.vishal.livechat.service.TokenService;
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
 * On CONNECT it validates the JWT from the "Authorization" header, rejects duplicate usernames
 * and attaches the user to the session. Browsers cannot set headers on a raw WebSocket
 * handshake, so the token travels in the STOMP CONNECT frame instead.
 */
@Component
public class AuthChannelInterceptor implements ChannelInterceptor {

    private final TokenService tokens;
    private final PresenceService presence;

    public AuthChannelInterceptor(TokenService tokens, PresenceService presence) {
        this.tokens = tokens;
        this.presence = presence;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor != null && StompCommand.CONNECT.equals(accessor.getCommand())) {
            String token = TokenService.bearer(accessor.getFirstNativeHeader("Authorization"));
            String username = tokens.verify(token)
                    .orElseThrow(() -> new MessagingException("UNAUTHORIZED: missing or invalid token"));
            if (!presence.registerSession(accessor.getSessionId(), username)) {
                throw new MessagingException("USERNAME_TAKEN: '" + username + "' is already connected");
            }
            accessor.setUser(new StompPrincipal(username));
        }
        return message;
    }
}
