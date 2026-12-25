package com.vishal.livechat.service;

import com.vishal.livechat.domain.Room;
import com.vishal.livechat.domain.RoomMember;
import com.vishal.livechat.domain.RoomVisibility;
import com.vishal.livechat.dto.Dtos.RoomResponse;
import com.vishal.livechat.repo.AccountRepository;
import com.vishal.livechat.repo.MemberRepository;
import com.vishal.livechat.repo.RoomRepository;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Channels and who may use them.
 *
 * Access: PUBLIC channels can be read and used by any logged-in user. PRIVATE channels are visible
 * and usable only by their members; the owner is a member and is the only one who can invite. A
 * non-member gets the same "not found" as for a channel that does not exist.
 *
 * Joining: "joined" (a row in room_member) decides what shows in a user's sidebar. Public channels
 * can be browsed, joined and left at any time. Private channels are joined by invitation only.
 */
@Service
public class RoomService {

    private final RoomRepository rooms;
    private final MemberRepository members;
    private final AccountRepository accounts;
    private final PresenceService presence;
    private final int maxRooms;
    private final String defaultRoom;

    // Constructor injection: Spring passes in the registered beans (like ASP.NET Core DI).
    public RoomService(RoomRepository rooms, MemberRepository members, AccountRepository accounts,
                       PresenceService presence,
                       @Value("${livechat.limits.max-rooms}") int maxRooms,
                       @Value("${livechat.default-room:general}") String defaultRoom) {
        this.rooms = rooms;
        this.members = members;
        this.accounts = accounts;
        this.presence = presence;
        this.maxRooms = maxRooms;
        this.defaultRoom = defaultRoom;
    }

    /**
     * Channels the user may see: all public ones plus their private ones, each flagged with whether
     * the user has joined it. A null user (not logged in) only sees public channels, none joined.
     */
    @Transactional(readOnly = true)
    public List<RoomResponse> listVisible(String username) {
        if (username == null) {
            return rooms.findByVisibilityOrderByNameAsc(RoomVisibility.PUBLIC).stream()
                    .map(room -> toResponse(room, false)).toList();
        }
        String key = lower(username);
        Set<Long> joined = new HashSet<>(members.findRoomIdsByUsername(key));
        return rooms.findVisibleTo(key, RoomVisibility.PUBLIC).stream()
                .map(room -> toResponse(room, joined.contains(room.getId()))).toList();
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
        members.save(new RoomMember(saved.getId(), lower(owner)));   // the creator has joined their own channel
        return toResponse(saved, true);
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
        return toResponse(room, true);
    }

    /** Leaves a public channel. Private channels cannot be left yet. */
    @Transactional
    public RoomResponse leave(Long roomId, String username) {
        Room room = requireAccessible(roomId, username);
        if (room.getVisibility() == RoomVisibility.PRIVATE) {
            throw ChatException.badRequest("CANNOT_LEAVE_PRIVATE", "Leaving a private channel is not supported yet");
        }
        members.deleteByRoomIdAndUsername(roomId, lower(username));
        return toResponse(room, false);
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

    /** Owner invites a user to a private channel. Inviting someone twice is harmless. */
    @Transactional
    public RoomResponse addMember(Long roomId, String actor, String newMember) {
        Room room = requireAccessible(roomId, actor);
        if (room.getVisibility() != RoomVisibility.PRIVATE) {
            throw ChatException.badRequest("NOT_PRIVATE", "Only private rooms have a member list");
        }
        if (room.getOwner() == null || !room.getOwner().equalsIgnoreCase(actor)) {
            throw ChatException.forbidden("NOT_OWNER", "Only the room owner can invite people");
        }
        String key = lower(newMember);
        if (!accounts.existsByUsernameLower(key)) {
            throw ChatException.notFound("USER_NOT_FOUND", "No registered user named '" + newMember + "'");
        }
        if (!members.existsByRoomIdAndUsername(roomId, key)) {
            members.save(new RoomMember(roomId, key));
        }
        return toResponse(room, true);   // from the invitee's point of view they are now a member
    }

    /** Members of a private channel (empty for public ones). Only people who can see the room may ask. */
    @Transactional(readOnly = true)
    public List<String> members(Long roomId, String actor) {
        Room room = requireAccessible(roomId, actor);
        if (room.getVisibility() != RoomVisibility.PRIVATE) {
            return List.of();
        }
        return members.findByRoomIdOrderByUsernameAsc(roomId).stream().map(RoomMember::getUsername).toList();
    }

    private boolean accessible(Room room, String username) {
        if (room.getVisibility() == RoomVisibility.PUBLIC) {
            return true;
        }
        return username != null && members.existsByRoomIdAndUsername(room.getId(), lower(username));
    }

    private RoomResponse toResponse(Room room, boolean member) {
        return new RoomResponse(room.getId(), room.getName(), presence.onlineCount(room.getId()),
                room.getVisibility().name(), room.getOwner(), member);
    }

    private static String lower(String username) {
        return username.toLowerCase(Locale.ROOT);
    }
}
