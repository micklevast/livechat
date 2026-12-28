package com.vishal.livechat.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.vishal.livechat.domain.Room;
import com.vishal.livechat.domain.RoomMember;
import com.vishal.livechat.domain.RoomRole;
import com.vishal.livechat.domain.RoomVisibility;
import com.vishal.livechat.domain.UserAccount;
import com.vishal.livechat.dto.Dtos.MemberResponse;
import com.vishal.livechat.repo.AccountRepository;
import com.vishal.livechat.repo.MemberRepository;
import com.vishal.livechat.repo.MessageReceiptRepository;
import com.vishal.livechat.repo.MessageRepository;
import com.vishal.livechat.repo.RoomRepository;
import com.vishal.livechat.service.ChannelAdminService.DeletedChannel;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class ChannelAdminServiceTest {

    @Mock
    private RoomService rooms;
    @Mock
    private RoomRepository roomRepository;
    @Mock
    private MemberRepository members;
    @Mock
    private AccountRepository accounts;
    @Mock
    private MessageRepository messages;
    @Mock
    private MessageReceiptRepository receipts;

    private ChannelAdminService service;
    private final Room club = room(7, "club", "Olivia", RoomVisibility.PUBLIC);
    private final Room builtIn = room(1, "general", null, RoomVisibility.PUBLIC);

    @BeforeEach
    void setUp() {
        // Default: nobody has joined. Tests then say who is an admin or a member, which overrides this.
        lenient().when(members.findByRoomIdAndUsername(any(), any())).thenReturn(Optional.empty());
        RoomPermissions permissions = new RoomPermissions(members, "siteboss");
        service = new ChannelAdminService(rooms, permissions, roomRepository, members, accounts, messages, receipts);
    }

    private static Room room(long id, String name, String owner, RoomVisibility visibility) {
        Room room = new Room(name, owner, visibility);
        ReflectionTestUtils.setField(room, "id", id);
        return room;
    }

    private static void assertCode(Throwable thrown, String code) {
        assertThat(thrown).isInstanceOfSatisfying(ChatException.class, e -> assertThat(e.getCode()).isEqualTo(code));
    }

    /** Makes "name" an admin (not owner) of the club, so permission checks pass for them. */
    private void givenAdmin(String name) {
        when(members.findByRoomIdAndUsername(7L, name)).thenReturn(Optional.of(RoomMember.admin(7L, name)));
    }

    private void givenPlainMember(String name) {
        when(members.findByRoomIdAndUsername(7L, name)).thenReturn(Optional.of(new RoomMember(7L, name)));
    }

    // ---- member list ----

    @Test
    void membersAreListedOwnerFirstThenAdminsThenMembersWithTheirRegisteredNames() {
        when(rooms.requireAccessible(7L, "peter")).thenReturn(club);
        when(members.findByRoomIdOrderByUsernameAsc(7L)).thenReturn(List.of(
                RoomMember.admin(7L, "olivia"), new RoomMember(7L, "peter"),
                RoomMember.admin(7L, "quinn"), new RoomMember(7L, "anna")));
        when(accounts.findByUsernameLowerIn(any())).thenReturn(List.of(
                new UserAccount("Olivia", "olivia", "h"), new UserAccount("Peter", "peter", "h"),
                new UserAccount("Quinn", "quinn", "h")));

        List<MemberResponse> list = service.members(7L, "peter");

        assertThat(list).extracting(MemberResponse::username, MemberResponse::role).containsExactly(
                org.assertj.core.groups.Tuple.tuple("Olivia", "OWNER"),
                org.assertj.core.groups.Tuple.tuple("Quinn", "ADMIN"),
                org.assertj.core.groups.Tuple.tuple("anna", "MEMBER"),   // no account row: falls back to the stored name
                org.assertj.core.groups.Tuple.tuple("Peter", "MEMBER"));
    }

    // ---- promote and demote ----

    @Test
    void anAdminCanPromoteAMemberToAdmin() {
        RoomMember peter = new RoomMember(7L, "peter");
        when(rooms.requireAccessible(7L, "quinn")).thenReturn(club);
        givenAdmin("quinn");
        when(members.findByRoomIdAndUsername(7L, "peter")).thenReturn(Optional.of(peter));
        when(accounts.findByUsernameLower("peter")).thenReturn(Optional.of(new UserAccount("Peter", "peter", "h")));

        MemberResponse result = service.promote(7L, "quinn", "Peter");

        assertThat(peter.getRole()).isEqualTo(RoomRole.ADMIN);
        assertThat(result.username()).isEqualTo("Peter");
        assertThat(result.role()).isEqualTo("ADMIN");
        verify(members).save(peter);
    }

    @Test
    void aPlainMemberCannotPromoteAnyone() {
        when(rooms.requireAccessible(7L, "peter")).thenReturn(club);
        givenPlainMember("peter");

        assertThatThrownBy(() -> service.promote(7L, "peter", "anna")).satisfies(e -> assertCode(e, "NOT_ADMIN"));
        verify(members, never()).save(any());
    }

    @Test
    void onlyPeopleWhoHaveJoinedCanBePromoted() {
        when(rooms.requireAccessible(7L, "olivia")).thenReturn(club);
        when(members.findByRoomIdAndUsername(7L, "ghost")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.promote(7L, "olivia", "ghost")).satisfies(e -> assertCode(e, "NOT_A_MEMBER"));
    }

    @Test
    void promotingTheOwnerOrAnExistingAdminChangesNothing() {
        when(rooms.requireAccessible(7L, "olivia")).thenReturn(club);
        when(members.findByRoomIdAndUsername(7L, "olivia")).thenReturn(Optional.of(RoomMember.admin(7L, "olivia")));
        when(accounts.findByUsernameLower("olivia")).thenReturn(Optional.empty());

        MemberResponse result = service.promote(7L, "olivia", "olivia");

        assertThat(result.role()).isEqualTo("OWNER");
        verify(members, never()).save(any());
    }

    @Test
    void anAdminCanDemoteAnotherAdmin() {
        RoomMember quinn = RoomMember.admin(7L, "quinn");
        when(rooms.requireAccessible(7L, "olivia")).thenReturn(club);
        when(members.findByRoomIdAndUsername(7L, "quinn")).thenReturn(Optional.of(quinn));
        when(accounts.findByUsernameLower("quinn")).thenReturn(Optional.empty());

        MemberResponse result = service.demote(7L, "olivia", "quinn");

        assertThat(quinn.getRole()).isEqualTo(RoomRole.MEMBER);
        assertThat(result.role()).isEqualTo("MEMBER");
        verify(members).save(quinn);
    }

    @Test
    void theOwnerCanNeverBeDemotedNotEvenByAnotherAdmin() {
        when(rooms.requireAccessible(7L, "quinn")).thenReturn(club);
        givenAdmin("quinn");
        when(members.findByRoomIdAndUsername(7L, "olivia")).thenReturn(Optional.of(RoomMember.admin(7L, "olivia")));

        assertThatThrownBy(() -> service.demote(7L, "quinn", "Olivia")).satisfies(e -> {
            assertCode(e, "OWNER_PROTECTED");
            assertThat(((ChatException) e).getStatus().value()).isEqualTo(403);
        });
        verify(members, never()).save(any());
    }

    @Test
    void aPlainMemberCannotDemoteAnAdmin() {
        when(rooms.requireAccessible(7L, "peter")).thenReturn(club);
        givenPlainMember("peter");

        assertThatThrownBy(() -> service.demote(7L, "peter", "quinn")).satisfies(e -> assertCode(e, "NOT_ADMIN"));
    }

    // ---- deleting a channel ----

    @Test
    void anAdminCanDeleteAChannelAfterTypingItsNameAndEverythingInsideIsRemoved() {
        when(rooms.requireAccessible(7L, "olivia")).thenReturn(club);
        when(members.findByRoomIdOrderByUsernameAsc(7L)).thenReturn(List.of(
                RoomMember.admin(7L, "olivia"), new RoomMember(7L, "peter")));

        DeletedChannel deleted = service.deleteChannel(7L, "olivia", "  CLUB ");   // case and spaces do not matter

        assertThat(deleted.name()).isEqualTo("club");
        assertThat(deleted.privateChannel()).isFalse();
        assertThat(deleted.memberUsernames()).containsExactly("olivia", "peter");
        InOrder order = inOrder(receipts, messages, members, roomRepository);
        order.verify(receipts).deleteAllByRoomId(7L);       // children first, parent last
        order.verify(messages).deleteAllByRoomId(7L);
        order.verify(members).deleteAllByRoomId(7L);
        order.verify(roomRepository).delete(club);
    }

    @Test
    void aPromotedAdminCanDeleteTheChannelToo() {
        when(rooms.requireAccessible(7L, "quinn")).thenReturn(club);
        givenAdmin("quinn");
        when(members.findByRoomIdOrderByUsernameAsc(7L)).thenReturn(List.of());

        service.deleteChannel(7L, "quinn", "club");

        verify(roomRepository).delete(club);
    }

    @Test
    void theChannelNameMustBeTypedExactly() {
        when(rooms.requireAccessible(7L, "olivia")).thenReturn(club);

        assertThatThrownBy(() -> service.deleteChannel(7L, "olivia", "clubb")).satisfies(e -> assertCode(e, "CONFIRM_MISMATCH"));
        assertThatThrownBy(() -> service.deleteChannel(7L, "olivia", null)).satisfies(e -> assertCode(e, "CONFIRM_MISMATCH"));
        verify(roomRepository, never()).delete(any());
        verify(messages, never()).deleteAllByRoomId(any());
    }

    @Test
    void aPlainMemberCannotDeleteTheChannel() {
        when(rooms.requireAccessible(7L, "peter")).thenReturn(club);
        givenPlainMember("peter");

        assertThatThrownBy(() -> service.deleteChannel(7L, "peter", "club")).satisfies(e -> assertCode(e, "NOT_ADMIN"));
        verify(roomRepository, never()).delete(any());
    }

    @Test
    void builtInChannelsCanNeverBeDeletedNotEvenBySiteAdmins() {
        when(rooms.requireAccessible(1L, "siteboss")).thenReturn(builtIn);

        assertThatThrownBy(() -> service.deleteChannel(1L, "siteboss", "general")).satisfies(e -> assertCode(e, "BUILT_IN_CHANNEL"));
        verify(roomRepository, never()).delete(any());
    }

    @Test
    void siteAdminsCanDeleteAPublicUserChannelForModeration() {
        when(rooms.requireAccessible(7L, "siteboss")).thenReturn(club);
        when(members.findByRoomIdOrderByUsernameAsc(7L)).thenReturn(List.of());

        service.deleteChannel(7L, "siteboss", "club");

        verify(roomRepository).delete(club);
    }

    @Test
    void deletingAPrivateChannelReportsItAsPrivateSoOnlyItsMembersAreTold() {
        Room secret = room(8, "secret", "olivia", RoomVisibility.PRIVATE);
        when(rooms.requireAccessible(8L, "olivia")).thenReturn(secret);
        when(members.findByRoomIdOrderByUsernameAsc(8L)).thenReturn(List.of(RoomMember.admin(8L, "olivia")));

        assertThat(service.deleteChannel(8L, "olivia", "secret").privateChannel()).isTrue();
    }

    // ---- removing a member ----

    @Test
    void anAdminCanRemoveAMember() {
        RoomMember peter = new RoomMember(7L, "peter");
        when(rooms.requireAccessible(7L, "olivia")).thenReturn(club);
        when(members.findByRoomIdAndUsername(7L, "peter")).thenReturn(Optional.of(peter));
        when(accounts.findByUsernameLower("peter")).thenReturn(Optional.empty());

        ChannelAdminService.RemovedMember removed = service.removeMember(7L, "olivia", "Peter");

        assertThat(removed.username()).isEqualTo("peter");
        assertThat(removed.roomName()).isEqualTo("club");
        verify(members).delete(peter);
    }

    @Test
    void theOwnerCanNeverBeRemovedNotEvenByAnotherAdmin() {
        when(rooms.requireAccessible(7L, "quinn")).thenReturn(club);
        givenAdmin("quinn");
        when(members.findByRoomIdAndUsername(7L, "olivia")).thenReturn(Optional.of(RoomMember.admin(7L, "olivia")));

        assertThatThrownBy(() -> service.removeMember(7L, "quinn", "Olivia")).satisfies(e -> assertCode(e, "OWNER_PROTECTED"));
        verify(members, never()).delete(any(RoomMember.class));
    }

    @Test
    void aPlainMemberCannotRemoveAnyone() {
        when(rooms.requireAccessible(7L, "peter")).thenReturn(club);
        givenPlainMember("peter");

        assertThatThrownBy(() -> service.removeMember(7L, "peter", "quinn")).satisfies(e -> assertCode(e, "NOT_ADMIN"));
        verify(members, never()).delete(any(RoomMember.class));
    }

    @Test
    void anAdminCannotRemoveThemselves() {
        RoomMember quinn = RoomMember.admin(7L, "quinn");
        when(rooms.requireAccessible(7L, "quinn")).thenReturn(club);
        givenAdmin("quinn");
        when(members.findByRoomIdAndUsername(7L, "quinn")).thenReturn(Optional.of(quinn));

        assertThatThrownBy(() -> service.removeMember(7L, "quinn", "quinn")).satisfies(e -> assertCode(e, "CANNOT_REMOVE_SELF"));
    }

    @Test
    void removingSomeoneWhoNeverJoinedIsNotFound() {
        when(rooms.requireAccessible(7L, "olivia")).thenReturn(club);

        assertThatThrownBy(() -> service.removeMember(7L, "olivia", "ghost")).satisfies(e -> assertCode(e, "NOT_A_MEMBER"));
    }

    // ---- invite suggestions ----

    private static com.vishal.livechat.domain.UserAccount account(String name) {
        return new com.vishal.livechat.domain.UserAccount(name, name.toLowerCase(), "hash");
    }

    @Test
    void suggestionsExcludeCurrentMembersAndYourselfAndAreCappedAtEight() {
        when(rooms.requireAccessible(7L, "olivia")).thenReturn(club);
        when(members.findUsernamesByRoomId(7L)).thenReturn(List.of("olivia", "vishal3"));
        List<com.vishal.livechat.domain.UserAccount> found = new java.util.ArrayList<>(List.of(
                account("Vishal1"), account("Vishal2"), account("Vishal3"), account("Vishal4"), account("Vishal5"),
                account("Vishal6"), account("Vishal7"), account("Vishal8"), account("Vishal9"), account("Vishal10")));
        when(accounts.findByUsernameLowerStartingWithOrderByUsernameLowerAsc(org.mockito.ArgumentMatchers.eq("vish"), any()))
                .thenReturn(found);

        List<String> names = service.suggestUsers(7L, "olivia", " Vish ");

        assertThat(names).hasSize(8).doesNotContain("Vishal3").startsWith("Vishal1", "Vishal2", "Vishal4");
    }

    @Test
    void emptyTextGivesNoSuggestionsAndPlainMembersCannotAsk() {
        when(rooms.requireAccessible(7L, "olivia")).thenReturn(club);
        assertThat(service.suggestUsers(7L, "olivia", "  ")).isEmpty();

        when(rooms.requireAccessible(7L, "peter")).thenReturn(club);
        givenPlainMember("peter");
        assertThatThrownBy(() -> service.suggestUsers(7L, "peter", "v")).satisfies(e -> assertCode(e, "NOT_ADMIN"));
    }
}
