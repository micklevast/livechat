package com.vishal.livechat.service;

import com.vishal.livechat.domain.Room;
import com.vishal.livechat.domain.RoomMember;
import com.vishal.livechat.domain.RoomVisibility;
import com.vishal.livechat.dto.Dtos.RoomResponse;
import com.vishal.livechat.repo.AccountRepository;
import com.vishal.livechat.repo.MemberRepository;
import com.vishal.livechat.repo.RoomRepository;
import com.vishal.livechat.service.RoomPermissions.Role;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Channels and who may use them.
 *
 * Access: PUBLIC channels can be read and used by any logged-in user. PRIVATE channels are visible
 * and usable only by their members. A non-member gets the same "not found" as for a channel that
 * does not exist. Who may moderate is decided by {@link RoomPermissions}.
 *
 * Joining: "joined" (a row in room_member) decides what shows in a user's sidebar. Public channels
 * can be browsed, joined and left at any time. Private channels are joined by invitation only.
 * The owner cannot leave their own channel (they delete it instead).
 */
@Service
public class RoomService {

    private final RoomRepository rooms;
    private final MemberRepository members;
    private final AccountRepository accounts;
    private final PresenceService presence;
    private final RoomPermissions permissions;
    private final int maxRooms;
    private final String defaultRoom;

    // Constructor injection: Spring passes in the registered beans (like ASP.NET Core DI).
    public RoomService(RoomRepository rooms, MemberRepository members, AccountRepository accounts,
                       PresenceService presence, RoomPermissions permissions,
                       @Value("${livechat.limits.max-rooms}") int maxRooms,
                       @Value("${livechat.default-room:general}") String defaultRoom) {
        this.rooms = rooms;
        this.members = members;
        this.accounts = accounts;
        this.presence = presence;
        this.permissions = permissions;
        this.maxRooms = maxRooms;
        this.defaultRoom = defaultRoom;
    }

    /**
     * Channels the user may see: all public ones plus their private ones, each flagged with whether
     * the user has joined it and what they may do there. A null user (not logged in) only sees public
     * channels, none joined.
     */
    @Transactional(readOnly = true)
    public List<RoomResponse> listVisible(String username) {
        if (username == null) {
            return rooms.findByVisibilityOrderByNameAsc(RoomVisibility.PUBLIC).stream()
                    .map(room -> toResponse(room, false, null, false)).toList();
        }
        String key = lower(username);
        Map<Long, RoomMember> mine = members.findByUsername(key).stream()
                .collect(Collectors.toMap(RoomMember::getRoomId, Function.identity()));
        return rooms.findVisibleTo(key, RoomVisibility.PUBLIC).stream().map(room -> {
            RoomMember membership = mine.get(room.getId());
            Role role = permissions.roleFor(room, username, membership);
            return toResponse(room, membership != null, role, permissions.isAdmin(room, role, username));
        }).toList();
    }

    @Transactional
    public RoomResponse create(String name, String visibility, String owner) {
        String trimmed = name.trim();
        if (rooms.count() >= maxRooms) {
            throw ChatException.conflict("ROOM_LIMIT", "Room limit reached (" + maxRooms + ")");
        }
        if (rooms.existsByNameIgnoreCase(trimmed)) {
            throw ChatException.conflict("ROOM_EXISTS", "A room named '" + trimmed + "' already exists");
        }
        RoomVisibility kind = visibility == null ? RoomVisibility.PUBLIC : RoomVisibility.valueOf(visibility);
        Room saved = rooms.save(new Room(trimmed, owner, kind));
        members.save(RoomMember.admin(saved.getId(), lower(owner)));   // the creator has joined, as admin
        return toResponse(saved, true, Role.OWNER, true);
    }

    /** True if the room exists and the user (null = anonymous) may see and use it. */
    @Transactional(readOnly = true)
    public boolean canAccess(Long roomId, String username) {
        return roomId != null && rooms.findById(roomId).map(room -> accessible(room, username)).orElse(false);
    }

    /** Returns the room, or throws "not found" if it does not exist OR the user may not see it. */
    @Transactional(readOnly = true)
    public Room requireAccessible(Long roomId, String username) {
        return rooms.findById(roomId)
                .filter(room -> accessible(room, username))
                .orElseThrow(() -> ChatException.notFound("ROOM_NOT_FOUND", "Room " + roomId + " does not exist"));
    }

    /** Existence check only (no permission check). Use requireAccessible for user-facing paths. */
    @Transactional(readOnly = true)
    public boolean exists(Long roomId) {
        return roomId != null && rooms.existsById(roomId);
    }

    public void requireRoom(Long roomId) {
        if (!exists(roomId)) {
            throw ChatException.notFound("ROOM_NOT_FOUND", "Room " + roomId + " does not exist");
        }
    }

    // ---- joining and leaving ----

    /** Joins a public channel (adds it to the user's sidebar). Joining twice is harmless. */
    @Transactional
    public RoomResponse join(Long roomId, String username) {
        Room room = requireAccessible(roomId, username);   // a private channel without an invitation stops here
        String key = lower(username);
        if (!members.existsByRoomIdAndUsername(roomId, key)) {
            members.save(new RoomMember(roomId, key));
        }
        Role role = permissions.roleOf(room, username);
        return toResponse(room, true, role, permissions.isAdmin(room, role, username));
    }

    /**
     * Leaves a channel (public or private). Leaving a private channel means you need a new invitation
     * to return. The owner cannot leave: they delete the channel instead. A leaving admin loses the role.
     */
    @Transactional
    public RoomResponse leave(Long roomId, String username) {
        Room room = requireAccessible(roomId, username);
        if (room.getOwner() != null && room.getOwner().equalsIgnoreCase(username)) {
            throw ChatException.badRequest("OWNER_CANNOT_LEAVE",
                    "You created this channel, so you cannot leave it. Delete the channel instead.");
        }
        members.deleteByRoomIdAndUsername(roomId, lower(username));
        return toResponse(room, false, null, permissions.isAdmin(room, null, username));
    }

    /** On a user's very first login (no channels yet), join them to the default public channel. */
    @Transactional
    public void ensureStarterMembership(String username) {
        String key = lower(username);
        if (members.countByUsername(key) == 0) {
            rooms.findByNameIgnoreCase(defaultRoom)
                    .filter(room -> room.getVisibility() == RoomVisibility.PUBLIC)
                    .ifPresent(room -> members.save(new RoomMember(room.getId(), key)));
        }
    }

    // ---- private channel invitations ----

    /** An admin invites a registered user to a private channel. Inviting someone twice is harmless. */
    @Transactional
    public RoomResponse addMember(Long roomId, String actor, String newMember) {
        Room room = requireAccessible(roomId, actor);
        if (room.getVisibility() != RoomVisibility.PRIVATE) {
            throw ChatException.badRequest("NOT_PRIVATE", "Only private rooms have a member list");
        }
        if (!permissions.isAdmin(room, actor)) {
            throw ChatException.forbidden("NOT_ADMIN", "Only channel admins can invite people");
        }
        String key = lower(newMember);
        if (!accounts.existsByUsernameLower(key)) {
            throw ChatException.notFound("USER_NOT_FOUND", "No registered user named '" + newMember + "'");
        }
        if (!members.existsByRoomIdAndUsername(roomId, key)) {
            members.save(new RoomMember(roomId, key));
        }
        return toResponse(room, true, Role.MEMBER, false);   // from the invitee's point of view
    }

    private boolean accessible(Room room, String username) {
        if (room.getVisibility() == RoomVisibility.PUBLIC) {
            return true;
        }
        return username != null && members.existsByRoomIdAndUsername(room.getId(), lower(username));
    }

    private RoomResponse toResponse(Room room, boolean member, Role role, boolean admin) {
        return new RoomResponse(room.getId(), room.getName(), presence.onlineCount(room.getId()),
                room.getVisibility().name(), room.getOwner(), member, role == null ? null : role.name(), admin);
    }

    private static String lower(String username) {
        return username.toLowerCase(Locale.ROOT);
    }
}
