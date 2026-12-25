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
        presence = new PresenceService();
    }

    @Test
    void rejectsDuplicateUsernamesCaseInsensitively() {
        assertThat(presence.registerSession("s1", "Alice")).isTrue();
        assertThat(presence.registerSession("s2", "alice")).isFalse();
        assertThat(presence.isOnline("ALICE")).isTrue();
    }

    @Test
    void joinListsSortedDistinctUsers() {
        presence.registerSession("s1", "bob");
        presence.registerSession("s2", "alice");
        presence.join(1L, "s1");

        assertThat(presence.join(1L, "s2")).containsExactly("alice", "bob");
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
    void disconnectRemovesUserEverywhereAndFreesTheName() {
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
    void disconnectOfAnUnknownSessionDoesNotTouchTheRealUser() {
        presence.registerSession("s1", "alice");

        assertThat(presence.disconnect("rejected-duplicate-session")).isNull();
        assertThat(presence.isOnline("alice")).isTrue();
    }
}
