package com.vishal.livechat.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.vishal.livechat.domain.Room;
import com.vishal.livechat.domain.RoomMember;
import com.vishal.livechat.domain.RoomVisibility;
import com.vishal.livechat.repo.MemberRepository;
import com.vishal.livechat.service.RoomPermissions.Role;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class RoomPermissionsTest {

    @Mock
    private MemberRepository members;

    private RoomPermissions permissions;

    @BeforeEach
    void setUp() {
        permissions = new RoomPermissions(members, " SiteBoss , other ");   // spaces and case are ignored
    }

    private static Room room(long id, String owner, RoomVisibility visibility) {
        Room room = new Room("r" + id, owner, visibility);
        ReflectionTestUtils.setField(room, "id", id);
        return room;
    }

    @Test
    void theCreatorIsTheOwnerWhateverTheCasing() {
        Room room = room(1, "Olivia", RoomVisibility.PUBLIC);

        assertThat(permissions.roleFor(room, "olivia", null)).isEqualTo(Role.OWNER);
        assertThat(permissions.isAdmin(room, Role.OWNER, "olivia")).isTrue();
    }

    @Test
    void membersAndAdminsAreToldApart() {
        Room room = room(1, "olivia", RoomVisibility.PUBLIC);

        assertThat(permissions.roleFor(room, "peter", new RoomMember(1L, "peter"))).isEqualTo(Role.MEMBER);
        assertThat(permissions.roleFor(room, "quinn", RoomMember.admin(1L, "quinn"))).isEqualTo(Role.ADMIN);
        assertThat(permissions.roleFor(room, "stranger", null)).isNull();
        assertThat(permissions.roleFor(room, null, null)).isNull();
    }

    @Test
    void onlyOwnersAndAdminsCanModerate() {
        Room room = room(1, "olivia", RoomVisibility.PUBLIC);

        assertThat(permissions.isAdmin(room, Role.OWNER, "olivia")).isTrue();
        assertThat(permissions.isAdmin(room, Role.ADMIN, "quinn")).isTrue();
        assertThat(permissions.isAdmin(room, Role.MEMBER, "peter")).isFalse();
        assertThat(permissions.isAdmin(room, null, "stranger")).isFalse();
    }

    @Test
    void siteAdminsModeratePublicChannelsOnly() {
        Room publicRoom = room(1, "olivia", RoomVisibility.PUBLIC);
        Room privateRoom = room(2, "olivia", RoomVisibility.PRIVATE);

        assertThat(permissions.isAdmin(publicRoom, null, "SITEBOSS")).isTrue();
        assertThat(permissions.isAdmin(publicRoom, null, "other")).isTrue();
        assertThat(permissions.isAdmin(privateRoom, null, "siteboss")).isFalse();   // no peeking into private channels
        assertThat(permissions.isSiteAdmin("siteboss")).isTrue();
        assertThat(permissions.isSiteAdmin("peter")).isFalse();
        assertThat(permissions.isSiteAdmin(null)).isFalse();
    }

    @Test
    void anEmptySiteAdminListMeansNoSiteAdmins() {
        RoomPermissions none = new RoomPermissions(members, "");

        assertThat(none.isSiteAdmin("anyone")).isFalse();
    }

    @Test
    void roleOfLooksTheMembershipUp() {
        Room room = room(1, "olivia", RoomVisibility.PUBLIC);
        when(members.findByRoomIdAndUsername(1L, "quinn")).thenReturn(Optional.of(RoomMember.admin(1L, "quinn")));
        when(members.findByRoomIdAndUsername(1L, "nobody")).thenReturn(Optional.empty());

        assertThat(permissions.roleOf(room, "Quinn")).isEqualTo(Role.ADMIN);
        assertThat(permissions.roleOf(room, "nobody")).isNull();
        assertThat(permissions.isAdmin(room, "quinn")).isTrue();
    }
}
