package com.vishal.livechat.web;

import com.vishal.livechat.dto.Dtos.AddMemberRequest;
import com.vishal.livechat.dto.Dtos.CreateRoomRequest;
import com.vishal.livechat.dto.Dtos.EditMessageRequest;
import com.vishal.livechat.dto.Dtos.MemberResponse;
import com.vishal.livechat.dto.Dtos.MessageResponse;
import com.vishal.livechat.dto.Dtos.PresenceEvent;
import com.vishal.livechat.dto.Dtos.RoleEvent;
import com.vishal.livechat.dto.Dtos.RoomEvent;
import com.vishal.livechat.dto.Dtos.RoomResponse;
import com.vishal.livechat.service.ChannelAdminService;
import com.vishal.livechat.service.ChannelAdminService.DeletedChannel;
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
import org.springframework.web.bind.annotation.PatchMapping;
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
    private final ChannelAdminService channelAdmin;
    private final MessageService messages;
    private final TokenService tokens;
    private final PresenceService presence;
    private final SimpMessagingTemplate messaging;

    public RoomController(RoomService rooms, ChannelAdminService channelAdmin, MessageService messages,
                          TokenService tokens, PresenceService presence, SimpMessagingTemplate messaging) {
        this.rooms = rooms;
        this.channelAdmin = channelAdmin;
        this.messages = messages;
        this.tokens = tokens;
        this.presence = presence;
        this.messaging = messaging;
    }

    // ---------- channels ----------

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

    /** Leave a channel. The owner cannot leave (they delete it); a private channel needs a new invitation to return. */
    @DeleteMapping("/{id}/membership")
    public RoomResponse leave(@RequestHeader(value = "Authorization", required = false) String authorization,
                              @PathVariable Long id) {
        return rooms.leave(id, requireUser(authorization));
    }

    /**
     * Deletes the channel with everything in it. Admins only, never the built-in channels, and the caller
     * must repeat the channel name as confirmation.
     */
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteChannel(@RequestHeader(value = "Authorization", required = false) String authorization,
                              @PathVariable Long id,
                              @RequestParam(required = false) String confirmName) {
        String actor = requireUser(authorization);
        DeletedChannel deleted = channelAdmin.deleteChannel(id, actor, confirmName);
        presence.clearRoom(id);
        RoomEvent event = new RoomEvent("DELETED", deleted.id(), deleted.name(), actor);
        if (deleted.privateChannel()) {
            deleted.memberUsernames().forEach(member -> presence.onlineName(member)
                    .ifPresent(name -> messaging.convertAndSendToUser(name, "/queue/rooms", event)));
        } else {
            messaging.convertAndSend("/topic/rooms", event);
        }
    }

    // ---------- members and admins ----------

    @GetMapping("/{id}/members")
    public List<MemberResponse> members(@RequestHeader(value = "Authorization", required = false) String authorization,
                                        @PathVariable Long id) {
        return channelAdmin.members(id, requireUser(authorization));
    }

    /** Suggestions for the invite box (channel admins only): names that start with the typed text. */
    @GetMapping("/{id}/user-suggestions")
    public List<String> userSuggestions(@RequestHeader(value = "Authorization", required = false) String authorization,
                                        @PathVariable Long id, @RequestParam(name = "q", defaultValue = "") String q) {
        return channelAdmin.suggestUsers(id, requireUser(authorization), q.length() > 20 ? q.substring(0, 20) : q);
    }

    /** An admin invites a registered user to a private channel. The invitee's room list updates live if they are online. */
    @PostMapping("/{id}/members")
    public List<MemberResponse> addMember(@RequestHeader(value = "Authorization", required = false) String authorization,
                                          @PathVariable Long id,
                                          @Valid @RequestBody AddMemberRequest request) {
        String actor = requireUser(authorization);
        RoomResponse room = rooms.addMember(id, actor, request.username());
        presence.onlineName(request.username())
                .ifPresent(name -> messaging.convertAndSendToUser(name, "/queue/rooms", room));
        return channelAdmin.members(id, actor);
    }

    /** An admin promotes a member to admin. */
    @PostMapping("/{id}/admins")
    public MemberResponse promote(@RequestHeader(value = "Authorization", required = false) String authorization,
                                  @PathVariable Long id,
                                  @Valid @RequestBody AddMemberRequest request) {
        MemberResponse member = channelAdmin.promote(id, requireUser(authorization), request.username());
        publishRole(id, member);
        return member;
    }

    /** An admin takes admin powers away from someone else. The owner cannot be demoted. */
    @DeleteMapping("/{id}/admins/{username}")
    public MemberResponse demote(@RequestHeader(value = "Authorization", required = false) String authorization,
                                 @PathVariable Long id,
                                 @PathVariable String username) {
        MemberResponse member = channelAdmin.demote(id, requireUser(authorization), username);
        publishRole(id, member);
        return member;
    }

    // ---------- messages ----------

    @GetMapping("/{id}/messages")
    public List<MessageResponse> history(@RequestHeader(value = "Authorization", required = false) String authorization,
                                         @PathVariable Long id,
                                         @RequestParam(required = false) Integer limit) {
        String viewer = optionalUser(authorization);
        rooms.requireAccessible(id, viewer);
        return messages.history(id, limit, viewer);
    }

    /** Edit your own message (within the edit window). Everyone in the channel sees the change live. */
    @PatchMapping("/{id}/messages/{messageId}")
    public MessageResponse editMessage(@RequestHeader(value = "Authorization", required = false) String authorization,
                                       @PathVariable Long id, @PathVariable Long messageId,
                                       @Valid @RequestBody EditMessageRequest request) {
        MessageResponse updated = messages.edit(id, messageId, requireUser(authorization), request.text());
        messaging.convertAndSend("/topic/room." + id + ".messages", updated);
        return updated;
    }

    /** Delete your own message, or any message if you are a channel admin. */
    @DeleteMapping("/{id}/messages/{messageId}")
    public MessageResponse deleteMessage(@RequestHeader(value = "Authorization", required = false) String authorization,
                                         @PathVariable Long id, @PathVariable Long messageId) {
        MessageResponse updated = messages.delete(id, messageId, requireUser(authorization));
        messaging.convertAndSend("/topic/room." + id + ".messages", updated);
        return updated;
    }

    /** Undo a delete (only by whoever deleted it, within the undo window). Everyone in the channel sees it come back. */
    @PostMapping("/{id}/messages/{messageId}/restore")
    public MessageResponse restoreMessage(@RequestHeader(value = "Authorization", required = false) String authorization,
                                          @PathVariable Long id, @PathVariable Long messageId) {
        MessageResponse restored = messages.restore(id, messageId, requireUser(authorization));
        // Broadcast without receipt data (it goes to the whole channel).
        messaging.convertAndSend("/topic/room." + id + ".messages", new MessageResponse(restored.id(), restored.roomId(),
                restored.sender(), restored.text(), restored.sentAt(), null, List.of(), restored.edited(), false, null));
        return restored;
    }

    /**
     * An admin removes someone from the channel. The owner can never be removed. The person is told live;
     * in a private channel they need a new invitation, in a public one they may join again.
     */
    @DeleteMapping("/{id}/members/{username}")
    public List<MemberResponse> removeMember(@RequestHeader(value = "Authorization", required = false) String authorization,
                                             @PathVariable Long id, @PathVariable String username) {
        String actor = requireUser(authorization);
        ChannelAdminService.RemovedMember removed = channelAdmin.removeMember(id, actor, username);
        List<String> online = presence.removeUser(id, removed.username());
        messaging.convertAndSend("/topic/room." + id + ".presence", new PresenceEvent("LEFT", id, removed.username(), online));
        presence.onlineName(removed.username()).ifPresent(name -> messaging.convertAndSendToUser(name, "/queue/rooms",
                new RoomEvent("REMOVED", id, removed.roomName(), actor)));
        return channelAdmin.members(id, actor);
    }

    private void publishRole(Long roomId, MemberResponse member) {
        messaging.convertAndSend("/topic/room." + roomId + ".roles", new RoleEvent(roomId, member.username(), member.role()));
    }

    private String requireUser(String authorization) {
        return tokens.verify(TokenService.bearer(authorization))
                .orElseThrow(() -> ChatException.unauthorized("Log in first"));
    }

    private String optionalUser(String authorization) {
        return tokens.verify(TokenService.bearer(authorization)).orElse(null);
    }
}
