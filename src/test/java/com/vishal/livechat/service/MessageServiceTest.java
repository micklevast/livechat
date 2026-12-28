package com.vishal.livechat.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.vishal.livechat.domain.ChatMessage;
import com.vishal.livechat.domain.MessageReceipt;
import com.vishal.livechat.domain.Room;
import com.vishal.livechat.domain.RoomVisibility;
import com.vishal.livechat.dto.Dtos.MessageResponse;
import com.vishal.livechat.repo.MessageReceiptRepository;
import com.vishal.livechat.repo.MessageRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class MessageServiceTest {

    @Mock
    private MessageRepository repository;
    @Mock
    private MessageReceiptRepository receipts;
    @Mock
    private RoomService rooms;
    @Mock
    private RoomPermissions permissions;

    private MessageService service;
    private final Room room = new Room("lobby", "olivia", RoomVisibility.PUBLIC);

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(room, "id", 1L);
        // maxLength 10, history default 2, history max 3, edit window 15 minutes
        service = new MessageService(repository, receipts, rooms, permissions, new RateLimiter(100, 1_000), new UndoBackupService(null, null, 60), 10, 2, 3, 15);
    }

    private static ChatMessage message(long id, String sender, String text) {
        ChatMessage m = new ChatMessage(1L, sender, text);
        ReflectionTestUtils.setField(m, "id", id);   // normally assigned by the database
        return m;
    }

    private static void assertCode(Throwable thrown, String code) {
        assertThat(thrown).isInstanceOfSatisfying(ChatException.class, e -> assertThat(e.getCode()).isEqualTo(code));
    }

    // ---- posting ----

    @Test
    void postTrimsAndSavesTheMessageAsSent() {
        when(repository.save(any(ChatMessage.class))).thenAnswer(inv -> inv.getArgument(0));

        MessageResponse response = service.post(1L, "alice", "  hello  ");

        assertThat(response.text()).isEqualTo("hello");
        assertThat(response.sender()).isEqualTo("alice");
        assertThat(response.roomId()).isEqualTo(1L);
        assertThat(response.status()).isEqualTo("SENT");   // saved, nobody else has it yet
        assertThat(response.seenBy()).isEmpty();
        assertThat(response.edited()).isFalse();
        assertThat(response.deleted()).isFalse();
    }

    @Test
    void blankMessagesAreRejectedAndNotSaved() {
        assertThatThrownBy(() -> service.post(1L, "alice", "   ")).satisfies(e -> assertCode(e, "EMPTY_MESSAGE"));
        verify(repository, never()).save(any());
    }

    @Test
    void tooLongMessagesAreRejected() {
        assertThatThrownBy(() -> service.post(1L, "alice", "12345678901")).satisfies(e -> assertCode(e, "MESSAGE_TOO_LONG"));
    }

    @Test
    void rateLimitIsEnforced() {
        MessageService strict = new MessageService(repository, receipts, rooms, permissions,
                new RateLimiter(1, 60_000), new UndoBackupService(null, null, 60), 10, 2, 3, 15);
        when(repository.save(any(ChatMessage.class))).thenAnswer(inv -> inv.getArgument(0));

        strict.post(1L, "alice", "one");

        assertThatThrownBy(() -> strict.post(1L, "alice", "two")).satisfies(e -> assertCode(e, "RATE_LIMITED"));
    }

    // ---- editing ----

    @Test
    void anAuthorCanEditTheirOwnMessageAndItIsMarkedEdited() {
        ChatMessage original = message(5, "Alice", "helo");
        when(rooms.requireAccessible(1L, "alice")).thenReturn(room);
        when(repository.findByIdAndRoomId(5L, 1L)).thenReturn(Optional.of(original));

        MessageResponse edited = service.edit(1L, 5L, "alice", "  hello  ");

        assertThat(edited.text()).isEqualTo("hello");
        assertThat(edited.edited()).isTrue();
        assertThat(edited.status()).isNull();   // the edit is broadcast to everyone, so no receipt data in it
        verify(repository).save(original);
    }

    @Test
    void editingToTheSameTextChangesNothing() {
        ChatMessage original = message(5, "alice", "hello");
        when(rooms.requireAccessible(1L, "alice")).thenReturn(room);
        when(repository.findByIdAndRoomId(5L, 1L)).thenReturn(Optional.of(original));

        MessageResponse result = service.edit(1L, 5L, "alice", "hello");

        assertThat(result.edited()).isFalse();
        verify(repository, never()).save(any());
    }

    @Test
    void nobodyCanEditSomeoneElsesMessageEvenAnAdmin() {
        when(rooms.requireAccessible(1L, "bob")).thenReturn(room);
        when(repository.findByIdAndRoomId(5L, 1L)).thenReturn(Optional.of(message(5, "alice", "hello")));

        assertThatThrownBy(() -> service.edit(1L, 5L, "bob", "hacked")).satisfies(e -> assertCode(e, "NOT_AUTHOR"));
        verify(repository, never()).save(any());
    }

    @Test
    void messagesCannotBeEditedAfterTheWindow() {
        ChatMessage old = message(5, "alice", "old");
        ReflectionTestUtils.setField(old, "sentAt", Instant.now().minus(Duration.ofMinutes(16)));
        when(rooms.requireAccessible(1L, "alice")).thenReturn(room);
        when(repository.findByIdAndRoomId(5L, 1L)).thenReturn(Optional.of(old));

        assertThatThrownBy(() -> service.edit(1L, 5L, "alice", "new")).satisfies(e -> assertCode(e, "EDIT_WINDOW_PASSED"));
    }

    @Test
    void aDeletedMessageCannotBeEdited() {
        ChatMessage gone = message(5, "alice", "x");
        gone.markDeleted("alice", Instant.now());
        when(rooms.requireAccessible(1L, "alice")).thenReturn(room);
        when(repository.findByIdAndRoomId(5L, 1L)).thenReturn(Optional.of(gone));

        assertThatThrownBy(() -> service.edit(1L, 5L, "alice", "again")).satisfies(e -> assertCode(e, "MESSAGE_DELETED"));
    }

    @Test
    void editsAreValidatedLikeNewMessages() {
        when(rooms.requireAccessible(1L, "alice")).thenReturn(room);
        when(repository.findByIdAndRoomId(5L, 1L)).thenReturn(Optional.of(message(5, "alice", "hello")));

        assertThatThrownBy(() -> service.edit(1L, 5L, "alice", "   ")).satisfies(e -> assertCode(e, "EMPTY_MESSAGE"));
        assertThatThrownBy(() -> service.edit(1L, 5L, "alice", "12345678901")).satisfies(e -> assertCode(e, "MESSAGE_TOO_LONG"));
    }

    // ---- deleting ----

    @Test
    void anAuthorCanDeleteTheirOwnMessageAndTheTextIsErased() {
        ChatMessage mine = message(5, "alice", "secret plan");
        when(rooms.requireAccessible(1L, "Alice")).thenReturn(room);
        when(repository.findByIdAndRoomId(5L, 1L)).thenReturn(Optional.of(mine));

        MessageResponse result = service.delete(1L, 5L, "Alice");

        assertThat(result.deleted()).isTrue();
        assertThat(result.text()).isEmpty();           // the content is gone from the database too
        assertThat(result.deletedBy()).isEqualTo("Alice");
        assertThat(mine.getText()).isEmpty();
    }

    @Test
    void aChannelAdminCanDeleteSomeoneElsesMessage() {
        ChatMessage theirs = message(5, "alice", "spam");
        when(rooms.requireAccessible(1L, "olivia")).thenReturn(room);
        when(repository.findByIdAndRoomId(5L, 1L)).thenReturn(Optional.of(theirs));
        when(permissions.isAdmin(room, "olivia")).thenReturn(true);

        MessageResponse result = service.delete(1L, 5L, "olivia");

        assertThat(result.deleted()).isTrue();
        assertThat(result.sender()).isEqualTo("alice");
        assertThat(result.deletedBy()).isEqualTo("olivia");   // shows it was removed by someone else
    }

    @Test
    void aPlainMemberCannotDeleteSomeoneElsesMessage() {
        when(rooms.requireAccessible(1L, "bob")).thenReturn(room);
        when(repository.findByIdAndRoomId(5L, 1L)).thenReturn(Optional.of(message(5, "alice", "hi")));
        when(permissions.isAdmin(room, "bob")).thenReturn(false);

        assertThatThrownBy(() -> service.delete(1L, 5L, "bob")).satisfies(e -> assertCode(e, "NOT_ALLOWED"));
        verify(repository, never()).save(any());
    }

    @Test
    void deletingTwiceIsHarmless() {
        ChatMessage gone = message(5, "alice", "x");
        gone.markDeleted("alice", Instant.parse("2026-01-01T00:00:00Z"));
        when(rooms.requireAccessible(1L, "alice")).thenReturn(room);
        when(repository.findByIdAndRoomId(5L, 1L)).thenReturn(Optional.of(gone));

        assertThat(service.delete(1L, 5L, "alice").deleted()).isTrue();
        assertThat(gone.getDeletedAt()).isEqualTo(Instant.parse("2026-01-01T00:00:00Z"));   // not touched again
        verify(repository, never()).save(any());
    }

    @Test
    void unknownMessagesAreNotFound() {
        when(rooms.requireAccessible(1L, "alice")).thenReturn(room);
        when(repository.findByIdAndRoomId(99L, 1L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.delete(1L, 99L, "alice")).satisfies(e -> assertCode(e, "MESSAGE_NOT_FOUND"));
    }

    // ---- history ----

    @Test
    void historyIsReturnedOldestFirstAndLimitIsClamped() {
        when(repository.findByRoomIdOrderBySentAtDescIdDesc(any(), any(Pageable.class)))
                .thenReturn(List.of(message(2, "bob", "second"), message(1, "alice", "first")));   // newest first

        List<MessageResponse> history = service.history(1L, 999, null);

        assertThat(history).extracting(MessageResponse::text).containsExactly("first", "second");
        verify(repository).findByRoomIdOrderBySentAtDescIdDesc(any(), org.mockito.ArgumentMatchers.argThat(
                (Pageable p) -> p.getPageSize() == 3));   // 999 clamped to history-max (3)
    }

    @Test
    void historyShowsDeletedAndEditedFlags() {
        ChatMessage deleted = message(2, "bob", "x");
        deleted.markDeleted("olivia", Instant.now());
        ChatMessage edited = message(1, "alice", "old");
        edited.edit("new", Instant.now());
        when(repository.findByRoomIdOrderBySentAtDescIdDesc(any(), any(Pageable.class))).thenReturn(List.of(deleted, edited));

        List<MessageResponse> history = service.history(1L, null, null);

        assertThat(history.get(0).edited()).isTrue();
        assertThat(history.get(1).deleted()).isTrue();
        assertThat(history.get(1).text()).isEmpty();
        assertThat(history.get(1).deletedBy()).isEqualTo("olivia");
    }

    @Test
    void anonymousReadersGetNoReceiptInformation() {
        when(repository.findByRoomIdOrderBySentAtDescIdDesc(any(), any(Pageable.class)))
                .thenReturn(List.of(message(1, "alice", "hi")));

        MessageResponse only = service.history(1L, null, null).get(0);

        assertThat(only.status()).isNull();
        assertThat(only.seenBy()).isEmpty();
        verify(receipts, never()).findByMessageIdIn(any());
    }

    @Test
    void ticksAreOnlyShownForTheReadersOwnMessages() {
        MessageReceipt seen = new MessageReceipt(1L, "bob");
        seen.markSeen(Instant.now());
        when(repository.findByRoomIdOrderBySentAtDescIdDesc(any(), any(Pageable.class)))
                .thenReturn(List.of(message(2, "bob", "reply"), message(1, "Alice", "hello")));
        when(receipts.findByMessageIdIn(List.of(1L))).thenReturn(List.of(seen));

        List<MessageResponse> history = service.history(1L, null, "alice");   // alice reading (case-insensitive)

        MessageResponse mine = history.get(0);
        MessageResponse theirs = history.get(1);
        assertThat(mine.text()).isEqualTo("hello");
        assertThat(mine.status()).isEqualTo("SEEN");
        assertThat(mine.seenBy()).containsExactly("bob");
        assertThat(theirs.status()).isNull();          // bob's message: alice learns nothing about his receipts
        assertThat(theirs.seenBy()).isEmpty();
    }

    @Test
    void anOwnMessageNobodyHasReceivedYetIsSent() {
        when(repository.findByRoomIdOrderBySentAtDescIdDesc(any(), any(Pageable.class)))
                .thenReturn(List.of(message(5, "alice", "anyone there?")));
        when(receipts.findByMessageIdIn(List.of(5L))).thenReturn(List.of());

        assertThat(service.history(1L, null, "alice").get(0).status()).isEqualTo("SENT");
    }

    // ---- undo ----

    @Test
    void theDeleterCanUndoWithinTheWindowAndTheTextComesBack() {
        ChatMessage mine = message(5, "alice", "secret plan");
        when(rooms.requireAccessible(1L, "alice")).thenReturn(room);
        when(repository.findByIdAndRoomId(5L, 1L)).thenReturn(Optional.of(mine));
        service.delete(1L, 5L, "alice");
        assertThat(mine.getText()).isEmpty();

        MessageResponse restored = service.restore(1L, 5L, "alice");

        assertThat(restored.deleted()).isFalse();
        assertThat(restored.text()).isEqualTo("secret plan");
        assertThat(mine.getDeletedBy()).isNull();
    }

    @Test
    void anAdminWhoRemovedSomeoneElsesMessageCanUndoItButTheAuthorCannot() {
        ChatMessage theirs = message(5, "alice", "spam");
        when(rooms.requireAccessible(1L, "olivia")).thenReturn(room);
        when(rooms.requireAccessible(1L, "alice")).thenReturn(room);
        when(repository.findByIdAndRoomId(5L, 1L)).thenReturn(Optional.of(theirs));
        when(permissions.isAdmin(room, "olivia")).thenReturn(true);
        service.delete(1L, 5L, "olivia");

        assertThatThrownBy(() -> service.restore(1L, 5L, "alice")).satisfies(e -> assertCode(e, "NOT_DELETER"));
        assertThat(service.restore(1L, 5L, "olivia").text()).isEqualTo("spam");
    }

    @Test
    void undoFailsAfterTheWindowHasPassed() {
        ChatMessage old = message(5, "alice", "late");
        old.markDeleted("alice", Instant.now().minusSeconds(61));
        when(rooms.requireAccessible(1L, "alice")).thenReturn(room);
        when(repository.findByIdAndRoomId(5L, 1L)).thenReturn(Optional.of(old));

        assertThatThrownBy(() -> service.restore(1L, 5L, "alice")).satisfies(e -> assertCode(e, "UNDO_EXPIRED"));
    }

    @Test
    void undoFailsOnceTheBackupCopyHasBeenErased() {
        ChatMessage gone = message(5, "alice", "x");
        gone.markDeleted("alice", Instant.now());
        ReflectionTestUtils.setField(gone, "deletedText", null);   // what the clean-up job does
        when(rooms.requireAccessible(1L, "alice")).thenReturn(room);
        when(repository.findByIdAndRoomId(5L, 1L)).thenReturn(Optional.of(gone));

        assertThatThrownBy(() -> service.restore(1L, 5L, "alice")).satisfies(e -> assertCode(e, "UNDO_EXPIRED"));
    }

    @Test
    void aMessageThatWasNeverDeletedCannotBeRestored() {
        when(rooms.requireAccessible(1L, "alice")).thenReturn(room);
        when(repository.findByIdAndRoomId(5L, 1L)).thenReturn(Optional.of(message(5, "alice", "fine")));

        assertThatThrownBy(() -> service.restore(1L, 5L, "alice")).satisfies(e -> assertCode(e, "UNDO_EXPIRED"));
    }
}
