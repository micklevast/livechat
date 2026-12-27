package com.vishal.livechat.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.vishal.livechat.service.PresenceService.Departure;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PresenceServiceTest {

    private PresenceService presence;

    @BeforeEach
    void setUp() {
        presence = new PresenceService(3);   // at most 3 tabs/devices per account in these tests
    }

    @Test
    void oneAccountCanHaveSeveralSessionsUpToTheLimit() {
        assertThat(presence.registerSession("s1", "Alice")).isTrue();
        assertThat(presence.registerSession("s2", "alice")).isTrue();   // same account, case-insensitive
        assertThat(presence.registerSession("s3", "ALICE")).isTrue();
        assertThat(presence.registerSession("s4", "Alice")).isFalse();  // over the limit of 3

        assertThat(presence.isOnline("ALICE")).isTrue();
        assertThat(presence.registerSession("s5", "bob")).isTrue();     // other accounts are unaffected
    }

    @Test
    void onlineNameReturnsTheCapitalisationUsedAtLogin() {
        presence.registerSession("s1", "MixedCase");

        assertThat(presence.onlineName("mixedcase")).contains("MixedCase");
        assertThat(presence.onlineName("nobody")).isEmpty();
    }

    @Test
    void joinListsSortedDistinctUsers() {
        presence.registerSession("s1", "bob");
        presence.registerSession("s2", "alice");
        presence.registerSession("s3", "alice");   // alice has two tabs
        presence.join(1L, "s1");
        presence.join(1L, "s2");

        assertThat(presence.join(1L, "s3")).containsExactly("alice", "bob");   // alice listed once
        assertThat(presence.onlineCount(1L)).isEqualTo(2);
        assertThat(presence.onlineUsers(2L)).isEmpty();
    }

    @Test
    void joiningWithoutConnectingIsRejected() {
        assertThatThrownBy(() -> presence.join(1L, "ghost")).isInstanceOf(ChatException.class);
    }

    @Test
    void leaveRemovesOnlyThatRoom() {
        presence.registerSession("s1", "alice");
        presence.join(1L, "s1");
        presence.join(2L, "s1");

        assertThat(presence.leave(1L, "s1")).isEmpty();
        assertThat(presence.isMember(1L, "s1")).isFalse();
        assertThat(presence.isMember(2L, "s1")).isTrue();
    }

    @Test
    void leavingFromOneTabKeepsTheUserInTheRoomThroughTheOtherTab() {
        presence.registerSession("s1", "alice");
        presence.registerSession("s2", "alice");
        presence.join(1L, "s1");
        presence.join(1L, "s2");

        assertThat(presence.leave(1L, "s1")).containsExactly("alice");   // still there via s2
        assertThat(presence.leave(1L, "s2")).isEmpty();
    }

    @Test
    void disconnectRemovesTheUserEverywhereWhenItWasTheirLastSession() {
        presence.registerSession("s1", "alice");
        presence.join(1L, "s1");
        presence.join(2L, "s1");

        Departure departure = presence.disconnect("s1");

        assertThat(departure.username()).isEqualTo("alice");
        assertThat(departure.roomIds()).containsExactlyInAnyOrder(1L, 2L);
        assertThat(presence.isOnline("alice")).isFalse();
        assertThat(presence.registerSession("s9", "alice")).isTrue();
    }

    @Test
    void closingOneTabDoesNotAnnounceALeaveWhileAnotherTabIsStillInTheRoom() {
        presence.registerSession("s1", "alice");
        presence.registerSession("s2", "alice");
        presence.join(1L, "s1");
        presence.join(1L, "s2");
        presence.join(2L, "s1");   // only the first tab is in room 2

        Departure departure = presence.disconnect("s1");

        assertThat(departure.roomIds()).containsExactly(2L);   // room 1 is still covered by s2
        assertThat(presence.isOnline("alice")).isTrue();
        assertThat(presence.onlineUsers(1L)).containsExactly("alice");
    }

    @Test
    void disconnectOfAnUnknownSessionDoesNotTouchTheRealUser() {
        presence.registerSession("s1", "alice");

        assertThat(presence.disconnect("rejected-session")).isNull();
        assertThat(presence.isOnline("alice")).isTrue();
    }

    @Test
    void clearRoomForgetsEveryoneInIt() {
        presence.registerSession("s1", "alice");
        presence.join(1L, "s1");

        presence.clearRoom(1L);

        assertThat(presence.onlineUsers(1L)).isEmpty();
        assertThat(presence.isMember(1L, "s1")).isFalse();
    }
}
