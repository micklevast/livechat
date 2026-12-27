package com.vishal.livechat.web;

import com.vishal.livechat.dto.Dtos.ActivityEvent;
import com.vishal.livechat.dto.Dtos.DeliveredRequest;
import com.vishal.livechat.dto.Dtos.ErrorResponse;
import com.vishal.livechat.dto.Dtos.MessageResponse;
import com.vishal.livechat.dto.Dtos.PresenceEvent;
import com.vishal.livechat.dto.Dtos.PrivateMessageRequest;
import com.vishal.livechat.dto.Dtos.PrivateMessageResponse;
import com.vishal.livechat.dto.Dtos.ReceiptEvent;
import com.vishal.livechat.dto.Dtos.SeenRequest;
import com.vishal.livechat.dto.Dtos.SendMessageRequest;
import com.vishal.livechat.dto.Dtos.TypingEvent;
import com.vishal.livechat.service.ChatException;
import com.vishal.livechat.service.MessageService;
import com.vishal.livechat.service.PresenceService;
import com.vishal.livechat.service.ReceiptService;
import com.vishal.livechat.service.RoomService;
import java.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;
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
    private final ReceiptService receipts;
    private final RoomService rooms;
    private final PresenceService presence;
    private final SimpMessagingTemplate messaging;   // used to push messages to destinations

    public ChatController(MessageService messages, ReceiptService receipts, RoomService rooms,
                          PresenceService presence, SimpMessagingTemplate messaging) {
        this.messages = messages;
        this.receipts = receipts;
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
            // The same person may still be in the room from another tab: only announce when they are really gone.
            if (online.stream().noneMatch(name -> name.equalsIgnoreCase(principal.getName()))) {
                publishPresence("LEFT", roomId, principal.getName(), online);
            }
        }
    }

    /** Persist, then broadcast to everyone subscribed to this room's message topic. */
    @MessageMapping("/chat.send/{roomId}")
    public void send(@DestinationVariable Long roomId, SendMessageRequest request, Principal principal,
                     @Header("simpSessionId") String sessionId) {
        requireMember(roomId, sessionId);
        MessageResponse saved = messages.post(roomId, principal.getName(), request.text());
        messaging.convertAndSend("/topic/room." + roomId + ".messages", saved);
        announceActivity(roomId, saved, principal.getName());
    }

    /**
     * Tells every other online member "something new in channel X" (no message text), so their page can
     * show unread counts and notifications for channels they are not looking at.
     */
    private void announceActivity(Long roomId, MessageResponse saved, String sender) {
        ActivityEvent event = new ActivityEvent(roomId, saved.id(), sender);
        for (String member : rooms.memberNames(roomId)) {
            if (!member.equalsIgnoreCase(sender)) {
                presence.onlineName(member).ifPresent(name ->
                        messaging.convertAndSendToUser(name, "/queue/activity", event));
            }
        }
    }

    @MessageMapping("/chat.typing/{roomId}")
    public void typing(@DestinationVariable Long roomId, Principal principal,
                       @Header("simpSessionId") String sessionId) {
        if (presence.isMember(roomId, sessionId)) {
            messaging.convertAndSend("/topic/room." + roomId + ".typing",
                    new TypingEvent(roomId, principal.getName()));
        }
    }

    /**
     * "My browser received these messages." Ticks only: ignored (not an error) if the sender has not
     * joined the room yet, because the browser may report before its join has been processed.
     */
    @MessageMapping("/chat.delivered/{roomId}")
    public void delivered(@DestinationVariable Long roomId, DeliveredRequest request, Principal principal,
                          @Header("simpSessionId") String sessionId) {
        if (request == null || !presence.isMember(roomId, sessionId)) {
            return;
        }
        notifySenders(roomId, receipts.markDelivered(roomId, principal.getName(), request.messageIds()));
    }

    /** "I have viewed everything up to this message." Marks all earlier unseen messages as seen too. */
    @MessageMapping("/chat.seen/{roomId}")
    public void seen(@DestinationVariable Long roomId, SeenRequest request, Principal principal,
                     @Header("simpSessionId") String sessionId) {
        if (request == null || !presence.isMember(roomId, sessionId)) {
            return;
        }
        rooms.markRead(roomId, principal.getName(), request.upToMessageId());
        notifySenders(roomId, receipts.markSeen(roomId, principal.getName(), request.upToMessageId()));
    }

    /** Each author is told only about THEIR OWN messages; the rest of the room never sees receipts. */
    private void notifySenders(Long roomId, List<ReceiptService.Notice> notices) {
        notices.stream()
                .collect(Collectors.groupingBy(ReceiptService.Notice::sender))
                .forEach((sender, group) -> presence.onlineName(sender).ifPresent(name ->
                        messaging.convertAndSendToUser(name, "/queue/receipts",
                                new ReceiptEvent(roomId, group.stream().map(ReceiptService.Notice::update).toList()))));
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
