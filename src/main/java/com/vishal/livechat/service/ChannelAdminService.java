package com.vishal.livechat.service;

import com.vishal.livechat.domain.Room;
import com.vishal.livechat.domain.RoomMember;
import com.vishal.livechat.domain.RoomRole;
import com.vishal.livechat.domain.UserAccount;
import com.vishal.livechat.dto.Dtos.MemberResponse;
import com.vishal.livechat.repo.AccountRepository;
import com.vishal.livechat.repo.MemberRepository;
import com.vishal.livechat.repo.MessageReceiptRepository;
import com.vishal.livechat.repo.MessageRepository;
import com.vishal.livechat.repo.RoomRepository;
import com.vishal.livechat.service.RoomPermissions.Role;
import org.springframework.data.domain.PageRequest;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What channel admins can do beyond chatting: see who is in the channel, promote and demote other
 * admins, and delete the whole channel. Every method re-checks permission on the server; the
 * buttons in the page are only a convenience.
 */
@Service
public class ChannelAdminService {

    /** What a deletion removed, so the controller can tell the right people. */
    public record DeletedChannel(Long id, String name, boolean privateChannel, List<String> memberUsernames) {
    }

    /** Who was removed from which channel. */
    public record RemovedMember(String username, String roomName) {
    }

    private final RoomService rooms;
    private final RoomPermissions permissions;
    private final RoomRepository roomRepository;
    private final MemberRepository members;
    private final AccountRepository accounts;
    private final MessageRepository messages;
    private final MessageReceiptRepository receipts;

    public ChannelAdminService(RoomService rooms, RoomPermissions permissions, RoomRepository roomRepository,
                               MemberRepository members, AccountRepository accounts, MessageRepository messages,
                               MessageReceiptRepository receipts) {
        this.rooms = rooms;
        this.permissions = permissions;
        this.roomRepository = roomRepository;
        this.members = members;
        this.accounts = accounts;
        this.messages = messages;
        this.receipts = receipts;
    }

    /** Everyone who has joined, owner first, then admins, then members. Anyone who can see the channel may ask. */
    @Transactional(readOnly = true)
    public List<MemberResponse> members(Long roomId, String actor) {
        Room room = rooms.requireAccessible(roomId, actor);
        List<RoomMember> rows = members.findByRoomIdOrderByUsernameAsc(roomId);
        Map<String, String> display = accounts.findByUsernameLowerIn(rows.stream().map(RoomMember::getUsername).toList())
                .stream().collect(Collectors.toMap(UserAccount::getUsernameLower, UserAccount::getUsername));
        return rows.stream()
                .map(row -> new MemberResponse(display.getOrDefault(row.getUsername(), row.getUsername()),
                        permissions.roleFor(room, row.getUsername(), row).name()))
                .sorted(Comparator.comparingInt((MemberResponse m) -> Role.valueOf(m.role()).ordinal())
                        .thenComparing(m -> m.username().toLowerCase(Locale.ROOT)))
                .toList();
    }

    /**
     * Name suggestions for the invite box: registered users whose name starts with what was typed, minus the
     * people already in the channel and yourself. Only channel admins may ask, so strangers cannot browse the user list.
     */
    @Transactional(readOnly = true)
    public List<String> suggestUsers(Long roomId, String actor, String typed) {
        requireAdmin(roomId, actor);
        String prefix = typed == null ? "" : typed.trim().toLowerCase(Locale.ROOT);
        if (prefix.isEmpty()) {
            return List.of();
        }
        java.util.Set<String> inside = members.findUsernamesByRoomId(roomId).stream().collect(Collectors.toSet());
        return accounts.findByUsernameLowerStartingWithOrderByUsernameLowerAsc(prefix, PageRequest.of(0, 30)).stream()
                .filter(a -> !inside.contains(a.getUsernameLower()) && !a.getUsernameLower().equals(actor.toLowerCase(Locale.ROOT)))
                .map(UserAccount::getUsername)
                .limit(8)
                .toList();
    }

    /** An admin makes a member an admin. The target must already have joined the channel. */
    @Transactional
    public MemberResponse promote(Long roomId, String actor, String target) {
        Room room = requireAdmin(roomId, actor);
        RoomMember member = requireMember(roomId, target);
        Role current = permissions.roleFor(room, target, member);
        if (current == Role.MEMBER) {
            member.setRole(RoomRole.ADMIN);
            members.save(member);
        }
        return response(room, member);
    }

    /** An admin removes another admin's powers. The owner can never be demoted. */
    @Transactional
    public MemberResponse demote(Long roomId, String actor, String target) {
        Room room = requireAdmin(roomId, actor);
        RoomMember member = requireMember(roomId, target);
        if (permissions.roleFor(room, target, member) == Role.OWNER) {
            throw ChatException.forbidden("OWNER_PROTECTED", "The channel owner cannot be demoted");
        }
        if (member.getRole() == RoomRole.ADMIN) {
            member.setRole(RoomRole.MEMBER);
            members.save(member);
        }
        return response(room, member);
    }

    /**
     * An admin removes another member. The owner can never be removed, and you cannot remove yourself
     * (use "Leave channel"). Their messages stay.
     */
    @Transactional
    public RemovedMember removeMember(Long roomId, String actor, String target) {
        Room room = requireAdmin(roomId, actor);
        RoomMember member = requireMember(roomId, target);
        if (permissions.roleFor(room, target, member) == Role.OWNER) {
            throw ChatException.forbidden("OWNER_PROTECTED", "The channel owner cannot be removed");
        }
        if (member.getUsername().equalsIgnoreCase(actor)) {
            throw ChatException.badRequest("CANNOT_REMOVE_SELF", "Use \"Leave channel\" to leave");
        }
        members.delete(member);
        String display = accounts.findByUsernameLower(member.getUsername()).map(UserAccount::getUsername)
                .orElse(member.getUsername());
        return new RemovedMember(display, room.getName());
    }

    /**
     * Deletes a channel with all its messages, receipts and memberships. Only admins may, the built-in
     * channels (no owner) can never be deleted, and the caller must type the channel name to confirm.
     */
    @Transactional
    public DeletedChannel deleteChannel(Long roomId, String actor, String confirmName) {
        Room room = rooms.requireAccessible(roomId, actor);
        if (room.getOwner() == null) {
            throw ChatException.badRequest("BUILT_IN_CHANNEL", "Built-in channels cannot be deleted");
        }
        if (!permissions.isAdmin(room, actor)) {
            throw ChatException.forbidden("NOT_ADMIN", "Only channel admins can delete the channel");
        }
        String typed = confirmName == null ? "" : confirmName.trim();
        if (!room.getName().equalsIgnoreCase(typed)) {
            throw ChatException.badRequest("CONFIRM_MISMATCH", "Type the channel name exactly to confirm deleting it");
        }
        List<String> memberNames = members.findByRoomIdOrderByUsernameAsc(roomId).stream()
                .map(RoomMember::getUsername).toList();
        receipts.deleteAllByRoomId(roomId);   // children first: receipts, then messages, then memberships
        messages.deleteAllByRoomId(roomId);
        members.deleteAllByRoomId(roomId);
        roomRepository.delete(room);
        return new DeletedChannel(roomId, room.getName(),
                room.getVisibility() == com.vishal.livechat.domain.RoomVisibility.PRIVATE, memberNames);
    }

    private Room requireAdmin(Long roomId, String actor) {
        Room room = rooms.requireAccessible(roomId, actor);
        if (!permissions.isAdmin(room, actor)) {
            throw ChatException.forbidden("NOT_ADMIN", "Only channel admins can do that");
        }
        return room;
    }

    private RoomMember requireMember(Long roomId, String target) {
        return members.findByRoomIdAndUsername(roomId, target.toLowerCase(Locale.ROOT))
                .orElseThrow(() -> ChatException.notFound("NOT_A_MEMBER", "'" + target + "' has not joined this channel"));
    }

    private MemberResponse response(Room room, RoomMember member) {
        String display = accounts.findByUsernameLower(member.getUsername()).map(UserAccount::getUsername)
                .orElse(member.getUsername());
        return new MemberResponse(display, permissions.roleFor(room, member.getUsername(), member).name());
    }
}
