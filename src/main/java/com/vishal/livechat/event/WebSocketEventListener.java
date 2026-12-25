package com.vishal.livechat.event;

import com.vishal.livechat.dto.Dtos.PresenceEvent;
import com.vishal.livechat.service.PresenceService;
import com.vishal.livechat.service.PresenceService.Departure;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

/** Reacts to connection lifecycle events: when a client disconnects, tell its rooms. */
@Component
public class WebSocketEventListener {

    private final PresenceService presence;
    private final SimpMessagingTemplate messaging;

    public WebSocketEventListener(PresenceService presence, SimpMessagingTemplate messaging) {
        this.presence = presence;
        this.messaging = messaging;
    }

    @EventListener
    public void onDisconnect(SessionDisconnectEvent event) {
        Departure departure = presence.disconnect(event.getSessionId());
        if (departure == null) {
            return;
        }
        for (Long roomId : departure.roomIds()) {
            messaging.convertAndSend("/topic/room." + roomId + ".presence",
                    new PresenceEvent("LEFT", roomId, departure.username(), presence.onlineUsers(roomId)));
        }
    }
}
