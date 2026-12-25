package com.vishal.livechat.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.vishal.livechat.domain.Room;
import com.vishal.livechat.domain.RoomMember;
import com.vishal.livechat.domain.RoomVisibility;
import com.vishal.livechat.dto.Dtos.RoomResponse;
import com.vishal.livechat.repo.AccountRepository;
import com.vishal.livechat.repo.MemberRepository;
import com.vishal.livechat.repo.RoomRepository;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class RoomServiceTest {

    @Mock
    private RoomRepository rooms;
    @Mock
    private MemberRepository members;
    @Mock
    private AccountRepository accounts;

    private RoomService service;

    @BeforeEach
    void setUp() {
        service = new RoomService(rooms, members, accounts, new PresenceService(), 3, "general");
    }

    private static Room room(long id, String name, String owner, RoomVisibility visibility) {
        Room room = new Room(name, owner, visibility);
        ReflectionTestUtils.setField(room, "id", id);   // normally assigned by the database
        return room;
    }

    private static void assertCode(Throwable thrown, String code) {
        assertThat(thrown).isInstanceOfSatisfying(ChatException.class, e -> assertThat(e.getCode()).isEqualTo(code));
    }

    // ---- create ----

    @Test
    void privateRoomMakesTheOwnerAMember() {
        when(rooms.count()).thenReturn(0L);
        when(rooms.existsByNameIgnoreCase("secret")).thenReturn(false);
        when(rooms.save(any(Room.class))).thenAnswer(inv -> {
            Room r = inv.getArgument(0);
            ReflectionTestUtils.setField(r, "id", 7L);
            return r;
        });

        RoomResponse created = service.create("secret", "PRIVATE", "Olivia");

        assertThat(created.visibility()).isEqualTo("PRIVATE");
        assertThat(created.owner()).isEqualTo("Olivia");
        verify(members).save(argThat((RoomMember m) -> m.getRoomId() == 7L && m.getUsername().equals("olivia")));
    }

    @Test
    void creatorOfAPublicChannelJoinsItToo() {
        when(rooms.count()).thenReturn(0L);
        when(rooms.existsByNameIgnoreCase("lobby")).thenReturn(false);
        when(rooms.save(any(Room.class))).thenAnswer(inv -> {
            Room r = inv.getArgument(0);
            ReflectionTestUtils.setField(r, "id", 5L);
            return r;
        });

        RoomResponse created = service.create("lobby", null, "Olivia");   // null visibility means PUBLIC

        assertThat(created.visibility()).isEqualTo("PUBLIC");
        assertThat(created.member()).isTrue();
        verify(members).save(argThat((RoomMember m) -> m.getRoomId() == 5L && m.getUsername().equals("olivia")));
    }

    @Test
    void duplicateNamesAndRoomLimitAreRejected() {
        when(rooms.count()).thenReturn(0L);
        when(rooms.existsByNameIgnoreCase("taken")).thenReturn(true);
        assertThatThrownBy(() -> service.create("taken", null, "olivia")).satisfies(e -> assertCode(e, "ROOM_EXISTS"));

        when(rooms.count()).thenReturn(3L);
        assertThatThrownBy(() -> service.create("another", null, "olivia")).satisfies(e -> assertCode(e, "ROOM_LIMIT"));
    }

    // ---- access ----

    @Test
    void publicRoomsAreOpenToEveryoneIncludingAnonymous() {
        when(rooms.findById(1L)).thenReturn(Optional.of(room(1, "lobby", null, RoomVisibility.PUBLIC)));

        assertThat(service.canAccess(1L, null)).isTrue();
        assertThat(service.canAccess(1L, "anyone")).isTrue();
    }

    @Test
    void privateRoomsAreOnlyOpenToMembers() {
        when(rooms.findById(7L)).thenReturn(Optional.of(room(7, "secret", "olivia", RoomVisibility.PRIVATE)));
        when(members.existsByRoomIdAndUsername(7L, "peter")).thenReturn(true);
        when(members.existsByRoomIdAndUsername(7L, "mallory")).thenReturn(false);

        assertThat(service.canAccess(7L, "Peter")).isTrue();            // case-insensitive
        assertThat(service.canAccess(7L, "mallory")).isFalse();
        assertThat(service.canAccess(7L, null)).isFalse();              // anonymous
    }

    @Test
    void nonMembersGetTheSameNotFoundAsForAMissingRoom() {
        when(rooms.findById(7L)).thenReturn(Optional.of(room(7, "secret", "olivia", RoomVisibility.PRIVATE)));
        when(rooms.findById(99L)).thenReturn(Optional.empty());
        when(members.existsByRoomIdAndUsername(7L, "mallory")).thenReturn(false);

        assertThatThrownBy(() -> service.requireAccessible(7L, "mallory")).satisfies(e -> assertCode(e, "ROOM_NOT_FOUND"));
        assertThatThrownBy(() -> service.requireAccessible(99L, "mallory")).satisfies(e -> assertCode(e, "ROOM_NOT_FOUND"));
    }

    @Test
    void anonymousUsersOnlyListPublicRooms() {
        Room lobby = room(1, "lobby", null, RoomVisibility.PUBLIC);
        when(rooms.findByVisibilityOrderByNameAsc(RoomVisibility.PUBLIC)).thenReturn(List.of(lobby));

        assertThat(service.listVisible(null)).extracting(RoomResponse::name).containsExactly("lobby");
    }

    // ---- listing, joining and leaving ----

    @Test
    void listingFlagsTheChannelsTheUserHasJoined() {
        Room lobby = room(1, "lobby", null, RoomVisibility.PUBLIC);
        Room secret = room(7, "secret", "olivia", RoomVisibility.PRIVATE);
        when(members.findRoomIdsByUsername("peter")).thenReturn(List.of(7L));
        when(rooms.findVisibleTo("peter", RoomVisibility.PUBLIC)).thenReturn(List.of(lobby, secret));

        List<RoomResponse> list = service.listVisible("Peter");

        assertThat(list).extracting(RoomResponse::name, RoomResponse::member)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("lobby", false),
                        org.assertj.core.groups.Tuple.tuple("secret", true));
    }

    @Test
    void joiningAPublicChannelAddsItOnceAndIsHarmlessTwice() {
        when(rooms.findById(1L)).thenReturn(Optional.of(room(1, "lobby", null, RoomVisibility.PUBLIC)));
        when(members.existsByRoomIdAndUsername(1L, "peter")).thenReturn(false, true);

        assertThat(service.join(1L, "Peter").member()).isTrue();
        service.join(1L, "peter");

        verify(members).save(argThat((RoomMember m) -> m.getRoomId() == 1L && m.getUsername().equals("peter")));
    }

    @Test
    void aPrivateChannelCannotBeJoinedWithoutAnInvitation() {
        when(rooms.findById(7L)).thenReturn(Optional.of(room(7, "secret", "olivia", RoomVisibility.PRIVATE)));
        when(members.existsByRoomIdAndUsername(7L, "mallory")).thenReturn(false);

        assertThatThrownBy(() -> service.join(7L, "mallory")).satisfies(e -> assertCode(e, "ROOM_NOT_FOUND"));
        verify(members, never()).save(any());
    }

    @Test
    void leavingAPublicChannelRemovesTheMembership() {
        when(rooms.findById(1L)).thenReturn(Optional.of(room(1, "lobby", null, RoomVisibility.PUBLIC)));

        assertThat(service.leave(1L, "Peter").member()).isFalse();

        verify(members).deleteByRoomIdAndUsername(1L, "peter");
    }

    @Test
    void aPrivateChannelCannotBeLeftYet() {
        when(rooms.findById(7L)).thenReturn(Optional.of(room(7, "secret", "olivia", RoomVisibility.PRIVATE)));
        when(members.existsByRoomIdAndUsername(7L, "olivia")).thenReturn(true);

        assertThatThrownBy(() -> service.leave(7L, "olivia")).satisfies(e -> assertCode(e, "CANNOT_LEAVE_PRIVATE"));
        verify(members, never()).deleteByRoomIdAndUsername(any(), any());
    }

    @Test
    void aBrandNewUserIsJoinedToTheDefaultChannelOnly() {
        when(members.countByUsername("newbie")).thenReturn(0L);
        when(rooms.findByNameIgnoreCase("general")).thenReturn(Optional.of(room(1, "general", null, RoomVisibility.PUBLIC)));

        service.ensureStarterMembership("Newbie");

        verify(members).save(argThat((RoomMember m) -> m.getRoomId() == 1L && m.getUsername().equals("newbie")));
    }

    @Test
    void aReturningUserIsNotRejoinedToTheDefaultChannel() {
        when(members.countByUsername("veteran")).thenReturn(2L);

        service.ensureStarterMembership("veteran");

        verify(rooms, never()).findByNameIgnoreCase(any());
        verify(members, never()).save(any());
    }

    // ---- invites ----

    @Test
    void ownerCanInviteAndInvitingTwiceDoesNotDuplicate() {
        when(rooms.findById(7L)).thenReturn(Optional.of(room(7, "secret", "olivia", RoomVisibility.PRIVATE)));
        when(members.existsByRoomIdAndUsername(7L, "olivia")).thenReturn(true);
        when(members.existsByRoomIdAndUsername(7L, "peter")).thenReturn(false, true);
        when(accounts.existsByUsernameLower("peter")).thenReturn(true);

        service.addMember(7L, "olivia", "Peter");
        service.addMember(7L, "olivia", "peter");

        verify(members).save(argThat((RoomMember m) -> m.getUsername().equals("peter")));   // saved exactly once
    }

    @Test
    void onlyRegisteredUsersCanBeInvited() {
        when(rooms.findById(7L)).thenReturn(Optional.of(room(7, "secret", "olivia", RoomVisibility.PRIVATE)));
        when(members.existsByRoomIdAndUsername(7L, "olivia")).thenReturn(true);
        when(accounts.existsByUsernameLower("ghost")).thenReturn(false);

        assertThatThrownBy(() -> service.addMember(7L, "olivia", "Ghost")).satisfies(e -> assertCode(e, "USER_NOT_FOUND"));
        verify(members, never()).save(any());
    }

    @Test
    void aMemberWhoIsNotTheOwnerCannotInvite() {
        when(rooms.findById(7L)).thenReturn(Optional.of(room(7, "secret", "olivia", RoomVisibility.PRIVATE)));
        when(members.existsByRoomIdAndUsername(7L, "peter")).thenReturn(true);

        assertThatThrownBy(() -> service.addMember(7L, "peter", "quinn")).satisfies(e -> {
            assertCode(e, "NOT_OWNER");
            assertThat(((ChatException) e).getStatus().value()).isEqualTo(403);
        });
        verify(members, never()).save(any());
    }

    @Test
    void publicRoomsCannotHaveMembersAdded() {
        when(rooms.findById(1L)).thenReturn(Optional.of(room(1, "lobby", "olivia", RoomVisibility.PUBLIC)));

        assertThatThrownBy(() -> service.addMember(1L, "olivia", "peter")).satisfies(e -> assertCode(e, "NOT_PRIVATE"));
    }
}
