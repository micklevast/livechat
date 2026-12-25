package com.vishal.livechat.web;

import com.vishal.livechat.dto.Dtos.AddMemberRequest;
import com.vishal.livechat.dto.Dtos.CreateRoomRequest;
import com.vishal.livechat.dto.Dtos.MessageResponse;
import com.vishal.livechat.dto.Dtos.RoomResponse;
import com.vishal.livechat.service.ChatException;
import com.vishal.livechat.service.MessageService;
import com.vishal.livechat.service.PresenceService;
import com.vishal.livechat.service.RoomService;
import com.vishal.livechat.service.TokenService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/rooms")
public class RoomController {

    private final RoomService rooms;
    private final MessageService messages;
    private final TokenService tokens;
    private final PresenceService presence;
    private final SimpMessagingTemplate messaging;

    public RoomController(RoomService rooms, MessageService messages, TokenService tokens,
                          PresenceService presence, SimpMessagingTemplate messaging) {
        this.rooms = rooms;
        this.messages = messages;
        this.tokens = tokens;
        this.presence = presence;
        this.messaging = messaging;
    }

    /** Public rooms for everyone; with a token, also the private rooms that user belongs to. */
    @GetMapping
    public List<RoomResponse> list(@RequestHeader(value = "Authorization", required = false) String authorization) {
        return rooms.listVisible(optionalUser(authorization));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RoomResponse create(@RequestHeader(value = "Authorization", required = false) String authorization,
                               @Valid @RequestBody CreateRoomRequest request) {
        String user = requireUser(authorization);
        RoomResponse created = rooms.create(request.name(), request.visibility(), user);
        if ("PUBLIC".equals(created.visibility())) {
            messaging.convertAndSend("/topic/rooms", created);            // everyone's room list refreshes
        } else {
            messaging.convertAndSendToUser(user, "/queue/rooms", created); // only the owner's
        }
        return created;
    }

    /** Join a public channel (it then shows in the user's sidebar). Private ones need an invitation. */
    @PostMapping("/{id}/join")
    public RoomResponse join(@RequestHeader(value = "Authorization", required = false) String authorization,
                             @PathVariable Long id) {
        return rooms.join(id, requireUser(authorization));
    }

    /** Leave a public channel (removes it from the sidebar; it stays browsable). */
    @DeleteMapping("/{id}/membership")
    public RoomResponse leave(@RequestHeader(value = "Authorization", required = false) String authorization,
                              @PathVariable Long id) {
        return rooms.leave(id, requireUser(authorization));
    }

    @GetMapping("/{id}/messages")
    public List<MessageResponse> history(@RequestHeader(value = "Authorization", required = false) String authorization,
                                         @PathVariable Long id,
                                         @RequestParam(required = false) Integer limit) {
        rooms.requireAccessible(id, optionalUser(authorization));
        return messages.history(id, limit);
    }

    @GetMapping("/{id}/members")
    public List<String> members(@RequestHeader(value = "Authorization", required = false) String authorization,
                                @PathVariable Long id) {
        return rooms.members(id, requireUser(authorization));
    }

    /** Owner-only: invite a user to a private room. The invitee's room list updates live if they are online. */
    @PostMapping("/{id}/members")
    public List<String> addMember(@RequestHeader(value = "Authorization", required = false) String authorization,
                                  @PathVariable Long id,
                                  @Valid @RequestBody AddMemberRequest request) {
        String actor = requireUser(authorization);
        RoomResponse room = rooms.addMember(id, actor, request.username());
        presence.onlineName(request.username())
                .ifPresent(name -> messaging.convertAndSendToUser(name, "/queue/rooms", room));
        return rooms.members(id, actor);
    }

    private String requireUser(String authorization) {
        return tokens.verify(TokenService.bearer(authorization))
                .orElseThrow(() -> ChatException.unauthorized("Log in first"));
    }

    private String optionalUser(String authorization) {
        return tokens.verify(TokenService.bearer(authorization)).orElse(null);
    }
}
