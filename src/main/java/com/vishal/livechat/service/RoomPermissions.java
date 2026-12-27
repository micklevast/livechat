package com.vishal.livechat.service;

import com.vishal.livechat.domain.Room;
import com.vishal.livechat.domain.RoomMember;
import com.vishal.livechat.domain.RoomRole;
import com.vishal.livechat.domain.RoomVisibility;
import com.vishal.livechat.repo.MemberRepository;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * One place that answers "who may do what in this channel?".
 *
 *  OWNER   the person who created the channel (stored on the room). Always an admin and cannot be demoted.
 *  ADMIN   promoted by another admin. May delete anyone's messages, invite to a private channel,
 *          promote and demote admins (not the owner), and delete the channel.
 *  MEMBER  everyone else who has joined.
 *
 * SITE ADMINS (a username list in the configuration) act as admins in PUBLIC channels only, so the
 * built-in channels can be moderated. They get no special access to private channels.
 */
@Component
public class RoomPermissions {

    public enum Role { OWNER, ADMIN, MEMBER }

    private final MemberRepository members;
    private final Set<String> siteAdmins;

    public RoomPermissions(MemberRepository members, @Value("${livechat.site-admins:}") String siteAdmins) {
        this.members = members;
        this.siteAdmins = Arrays.stream(siteAdmins.split(","))
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    public boolean isSiteAdmin(String user) {
        return user != null && siteAdmins.contains(user.toLowerCase(Locale.ROOT));
    }

    /** The user's role from data already loaded; null if they are neither the owner nor a member. */
    public Role roleFor(Room room, String user, RoomMember membership) {
        if (user == null) {
            return null;
        }
        if (room.getOwner() != null && room.getOwner().equalsIgnoreCase(user)) {
            return Role.OWNER;
        }
        if (membership == null) {
            return null;
        }
        return membership.getRole() == RoomRole.ADMIN ? Role.ADMIN : Role.MEMBER;
    }

    /** Looks the membership up, then works out the role. */
    public Role roleOf(Room room, String user) {
        if (user == null) {
            return null;
        }
        RoomMember membership = members.findByRoomIdAndUsername(room.getId(), user.toLowerCase(Locale.ROOT)).orElse(null);
        return roleFor(room, user, membership);
    }

    public boolean isAdmin(Room room, Role role, String user) {
        if (role == Role.OWNER || role == Role.ADMIN) {
            return true;
        }
        return room.getVisibility() == RoomVisibility.PUBLIC && isSiteAdmin(user);
    }

    public boolean isAdmin(Room room, String user) {
        return isAdmin(room, roleOf(room, user), user);
    }
}
