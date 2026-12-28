package com.vishal.livechat.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.vishal.livechat.domain.ChatMessage;
import com.vishal.livechat.domain.Room;
import com.vishal.livechat.domain.RoomVisibility;
import com.vishal.livechat.dto.Dtos.RoomResponse;
import com.vishal.livechat.repo.MessageRepository;
import com.vishal.livechat.repo.RoomRepository;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Real database (H2) tests for the 90-day clean-up and for unread counts. */
@SpringBootTest(properties = {
        "livechat.retention.enabled=false",       // the scheduled run must not interfere; tests call purge() themselves
        "livechat.retention.keep-newest-per-room=5",
        "livechat.retention.batch-size=3",        // small batches so the loop is exercised
        "livechat.limits.max-rooms=1000"})
class RetentionAndUnreadTest {

    @Autowired RetentionService retention;
    @Autowired RoomService roomService;
    @Autowired RoomRepository rooms;
    @Autowired MessageRepository messages;
    @Autowired MessageService messageService;
    @Autowired UndoBackupService undoBackups;

    private Room newRoom(String name) {
        return rooms.save(new Room(name + System.nanoTime(), "alice", RoomVisibility.PUBLIC));
    }

    private ChatMessage msg(Room room, String sender, int daysOld) {
        ChatMessage m = new ChatMessage(room.getId(), sender, "text");
        m.backdateTo(Instant.now().minus(Duration.ofDays(daysOld)));
        return messages.save(m);
    }

    @Test
    void deletesOldMessagesButKeepsTheNewestFivePerChannel() {
        Room room = newRoom("ret");
        for (int i = 0; i < 10; i++) {
            msg(room, "alice", 200);            // 10 very old ones
        }
        for (int i = 0; i < 2; i++) {
            msg(room, "alice", 1);              // 2 recent ones
        }
        retention.purge(Instant.now());
        // newest five stay (2 recent + 3 old); the other 7 old go
        assertThat(messages.findNewestIds(room.getId(), org.springframework.data.domain.PageRequest.of(0, 100))).hasSize(5);
    }

    @Test
    void recentMessagesAreNeverDeletedEvenBeyondTheKeepLimit() {
        Room room = newRoom("recent");
        for (int i = 0; i < 12; i++) {
            msg(room, "alice", 10);
        }
        retention.purge(Instant.now());
        assertThat(messages.findNewestIds(room.getId(), org.springframework.data.domain.PageRequest.of(0, 100))).hasSize(12);
    }

    @Test
    void aQuietChannelWithFewMessagesKeepsEverythingEvenIfOld() {
        Room room = newRoom("quiet");
        for (int i = 0; i < 4; i++) {
            msg(room, "alice", 400);
        }
        retention.purge(Instant.now());
        assertThat(messages.findNewestIds(room.getId(), org.springframework.data.domain.PageRequest.of(0, 100))).hasSize(4);
        assertThat(rooms.findById(room.getId())).isPresent();   // channels are never deleted
    }

    @Test
    void unreadCountsOnlyOthersMessagesAfterJoining() {
        Room room = newRoom("unread");
        msg(room, "alice", 0);                                   // before bob joins: not unread for him
        roomService.join(room.getId(), "bob");
        msg(room, "alice", 0);
        msg(room, "alice", 0);
        msg(room, "bob", 0);                                     // his own: never unread

        assertThat(unreadFor("bob", room)).isEqualTo(2);

        Long newest = messages.maxIdInRoom(room.getId());
        roomService.markRead(room.getId(), "bob", newest);
        assertThat(unreadFor("bob", room)).isZero();

        msg(room, "alice", 0);
        assertThat(unreadFor("bob", room)).isEqualTo(1);
        roomService.markRead(room.getId(), "bob", 1L);           // moving backwards is ignored
        assertThat(unreadFor("bob", room)).isEqualTo(1);
    }

    private int unreadFor(String user, Room room) {
        return roomService.listVisible(user).stream()
                .filter(r -> r.id().equals(room.getId())).map(RoomResponse::unread).findFirst().orElseThrow();
    }

    @Test
    void theCleanupJobMakesDeletionsFinalAfterTheUndoWindow() {
        Room room = newRoom("undo");
        Long id = messageService.post(room.getId(), "alice", "to be deleted").id();
        messageService.delete(room.getId(), id, "alice");

        undoBackups.sweep(Instant.now());                       // inside the window: the copy is kept
        assertThat(messageService.restore(room.getId(), id, "alice").text()).isEqualTo("to be deleted");

        messageService.delete(room.getId(), id, "alice");
        int erased = undoBackups.sweep(Instant.now().plusSeconds(120));   // after the window: erased for good
        assertThat(erased).isGreaterThanOrEqualTo(1);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> messageService.restore(room.getId(), id, "alice"))
                .isInstanceOf(ChatException.class);
        assertThat(messages.findById(id).orElseThrow().getText()).isEmpty();
    }
}
