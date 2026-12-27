package com.vishal.livechat.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.vishal.livechat.domain.ChatMessage;
import com.vishal.livechat.domain.MessageReceipt;
import com.vishal.livechat.repo.MessageReceiptRepository;
import com.vishal.livechat.repo.MessageRepository;
import com.vishal.livechat.service.ReceiptService.Notice;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class ReceiptServiceTest {

    @Mock
    private MessageRepository messages;
    @Mock
    private MessageReceiptRepository receipts;

    private ReceiptService service;

    @BeforeEach
    void setUp() {
        service = new ReceiptService(messages, receipts);
    }

    private static ChatMessage message(long id, String sender) {
        ChatMessage m = new ChatMessage(1L, sender, "text " + id);
        ReflectionTestUtils.setField(m, "id", id);
        return m;
    }

    /** Pretends the database stores whatever is saved, so summaries see the new receipt. */
    private List<MessageReceipt> fakeDatabase() {
        List<MessageReceipt> db = new ArrayList<>();
        when(receipts.findByMessageIdIn(any())).thenAnswer(inv -> db.stream()
                .filter(r -> ((java.util.Collection<?>) inv.getArgument(0)).contains(r.getMessageId())).toList());
        when(receipts.save(any(MessageReceipt.class))).thenAnswer(inv -> {
            MessageReceipt r = inv.getArgument(0);
            if (!db.contains(r)) {
                db.add(r);
            }
            return r;
        });
        return db;
    }

    @Test
    void deliveryIsRecordedAndReportedToTheAuthor() {
        when(messages.findByIdInAndRoomId(List.of(10L), 1L)).thenReturn(List.of(message(10, "Alice")));
        fakeDatabase();

        List<Notice> notices = service.markDelivered(1L, "Bob", List.of(10L));

        assertThat(notices).hasSize(1);
        assertThat(notices.get(0).sender()).isEqualTo("Alice");           // routed to the author only
        assertThat(notices.get(0).update().messageId()).isEqualTo(10L);
        assertThat(notices.get(0).update().status()).isEqualTo("DELIVERED");
        assertThat(notices.get(0).update().seenBy()).isEmpty();
    }

    @Test
    void youCannotMarkYourOwnMessagesAsDelivered() {
        when(messages.findByIdInAndRoomId(List.of(10L), 1L)).thenReturn(List.of(message(10, "Alice")));

        assertThat(service.markDelivered(1L, "alice", List.of(10L))).isEmpty();   // case-insensitive
        verify(receipts, never()).save(any());
    }

    @Test
    void reportingTheSameDeliveryTwiceChangesNothingTheSecondTime() {
        when(messages.findByIdInAndRoomId(List.of(10L), 1L)).thenReturn(List.of(message(10, "Alice")));
        fakeDatabase();

        assertThat(service.markDelivered(1L, "bob", List.of(10L))).hasSize(1);
        assertThat(service.markDelivered(1L, "bob", List.of(10L))).isEmpty();
    }

    @Test
    void seeingMarksEveryUnseenMessageUpToTheGivenOneAsSeen() {
        when(messages.findUnseen(any(), any(), any(), any(Pageable.class)))
                .thenReturn(List.of(message(12, "Alice"), message(11, "Carol")));
        fakeDatabase();

        List<Notice> notices = service.markSeen(1L, "Bob", 12L);

        assertThat(notices).extracting(Notice::sender).containsExactlyInAnyOrder("Alice", "Carol");
        assertThat(notices).allSatisfy(n -> {
            assertThat(n.update().status()).isEqualTo("SEEN");
            assertThat(n.update().seenBy()).containsExactly("bob");
        });
    }

    @Test
    void seeingAMessageThatWasAlreadyDeliveredUpgradesItToSeen() {
        MessageReceipt existing = new MessageReceipt(10L, "bob");
        existing.markDelivered(Instant.now());
        when(messages.findUnseen(any(), any(), any(), any(Pageable.class))).thenReturn(List.of(message(10, "Alice")));
        List<MessageReceipt> db = fakeDatabase();
        db.add(existing);

        List<Notice> notices = service.markSeen(1L, "bob", 10L);

        assertThat(notices).hasSize(1);
        assertThat(notices.get(0).update().status()).isEqualTo("SEEN");
        assertThat(existing.getSeenAt()).isNotNull();
    }

    @Test
    void nothingToReportWhenThereAreNoUnseenMessages() {
        when(messages.findUnseen(any(), any(), any(), any(Pageable.class))).thenReturn(List.of());

        assertThat(service.markSeen(1L, "bob", 50L)).isEmpty();
        verify(receipts, never()).save(any());
    }

    @Test
    void anotherPersonSeeingItKeepsBothNamesInSeenBy() {
        MessageReceipt carolSeen = new MessageReceipt(10L, "carol");
        carolSeen.markSeen(Instant.now());
        when(messages.findUnseen(any(), any(), any(), any(Pageable.class))).thenReturn(List.of(message(10, "Alice")));
        List<MessageReceipt> db = fakeDatabase();
        db.add(carolSeen);

        List<Notice> notices = service.markSeen(1L, "bob", 10L);

        assertThat(notices.get(0).update().seenBy()).containsExactly("bob", "carol");
    }

    @Test
    void missingOrEmptyInputIsIgnored() {
        assertThat(service.markDelivered(1L, "bob", null)).isEmpty();
        assertThat(service.markDelivered(1L, "bob", List.of())).isEmpty();
        assertThat(service.markSeen(1L, "bob", null)).isEmpty();
    }
}
