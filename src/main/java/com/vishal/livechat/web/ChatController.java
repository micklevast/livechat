package com.vishal.livechat.web;

import com.vishal.livechat.dto.Dtos.ErrorResponse;
import com.vishal.livechat.dto.Dtos.MessageResponse;
import com.vishal.livechat.dto.Dtos.PresenceEvent;
import com.vishal.livechat.dto.Dtos.PrivateMessageRequest;
import com.vishal.livechat.dto.Dtos.PrivateMessageResponse;
import com.vishal.livechat.dto.Dtos.SendMessageRequest;
import com.vishal.livechat.dto.Dtos.TypingEvent;
import com.vishal.livechat.service.ChatException;
import com.vishal.livechat.service.MessageService;
import com.vishal.livechat.service.PresenceService;
import com.vishal.livechat.service.RoomService;
import java.security.Principal;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.annotation.SendToUser;
import org.springframework.stereotype.Controller;

/**
 * STOMP "controller": @MessageMapping methods are like Web API actions, but they react to
 * messages sent to /app/... over the open WebSocket instead of HTTP requests.
 */
@Controller
public class ChatController {

    private static final Logger log = LoggerFactory.getLogger(ChatController.class);

    private final MessageService messages;
    private final RoomService rooms;
    private final PresenceService presence;
    private final SimpMessagingTemplate messaging;   // used to push messages to destinations

    public ChatController(MessageService messages, RoomService rooms, PresenceService presence,
                          SimpMessagingTemplate messaging) {
        this.messages = messages;
        this.rooms = rooms;
        this.presence = presence;
        this.messaging = messaging;
    }

    /** Client sends to /app/room.join/{roomId} after subscribing to the room's topics. */
    @MessageMapping("/room.join/{roomId}")
    public void join(@DestinationVariable Long roomId, Principal principal,
                     @Header("simpSessionId") String sessionId) {
        rooms.requireAccessible(roomId, principal.getName());   // private rooms: members only
        List<String> online = presence.join(roomId, sessionId);
        publishPresence("JOINED", roomId, principal.getName(), online);
    }

    @MessageMapping("/room.leave/{roomId}")
    public void leave(@DestinationVariable Long roomId, Principal principal,
                      @Header("simpSessionId") String sessionId) {
        if (presence.isMember(roomId, sessionId)) {
            List<String> online = presence.leave(roomId, sessionId);
            publishPresence("LEFT", roomId, principal.getName(), online);
        }
    }

    /** Persist, then broadcast to everyone subscribed to this room's message topic. */
    @MessageMapping("/chat.send/{roomId}")
    public void send(@DestinationVariable Long roomId, SendMessageRequest request, Principal principal,
                     @Header("simpSessionId") String sessionId) {
        requireMember(roomId, sessionId);
        MessageResponse saved = messages.post(roomId, principal.getName(), request.text());
        messaging.convertAndSend("/topic/room." + roomId + ".messages", saved);
    }

    @MessageMapping("/chat.typing/{roomId}")
    public void typing(@DestinationVariable Long roomId, Principal principal,
                       @Header("simpSessionId") String sessionId) {
        if (presence.isMember(roomId, sessionId)) {
            messaging.convertAndSend("/topic/room." + roomId + ".typing",
                    new TypingEvent(roomId, principal.getName()));
        }
    }

    /** Direct message: delivered only to the recipient (and echoed to the sender). */
    @MessageMapping("/chat.private")
    public void sendPrivate(PrivateMessageRequest request, Principal principal) {
        String from = principal.getName();
        String typed = request.to() == null ? "" : request.to().trim();
        // Routing to a user is case-sensitive, so use the name exactly as that person logged in.
        String to = presence.onlineName(typed)
                .orElseThrow(() -> ChatException.notFound("USER_OFFLINE", "'" + typed + "' is not online"));
        String text = messages.validateOutgoing(from, request.text());
        PrivateMessageResponse payload = new PrivateMessageResponse(from, to, text, Instant.now().toString());
        messaging.convertAndSendToUser(to, "/queue/private", payload);
        if (!to.equalsIgnoreCase(from)) {
            messaging.convertAndSendToUser(from, "/queue/private", payload);
        }
    }

    /** Errors go only to the user who caused them: /user/queue/errors. */
    @MessageExceptionHandler(ChatException.class)
    @SendToUser(value = "/queue/errors", broadcast = false)
    public ErrorResponse handleChatException(ChatException e) {
        return new ErrorResponse(e.getCode(), e.getMessage());
    }

    @MessageExceptionHandler(Exception.class)
    @SendToUser(value = "/queue/errors", broadcast = false)
    public ErrorResponse handleUnexpected(Exception e) {
        log.warn("Unexpected error handling STOMP message", e);
        return new ErrorResponse("BAD_REQUEST", "Could not process that message");
    }

    private void requireMember(Long roomId, String sessionId) {
        if (!presence.isMember(roomId, sessionId)) {
            throw ChatException.badRequest("NOT_IN_ROOM", "Join the room before sending messages");
        }
    }

    private void publishPresence(String type, Long roomId, String user, List<String> online) {
        messaging.convertAndSend("/topic/room." + roomId + ".presence",
                new PresenceEvent(type, roomId, user, online));
    }
}
