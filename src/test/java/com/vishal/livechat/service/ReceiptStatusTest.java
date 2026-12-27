package com.vishal.livechat.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.vishal.livechat.domain.MessageReceipt;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReceiptStatusTest {

    private static MessageReceipt delivered(String user) {
        MessageReceipt r = new MessageReceipt(1L, user);
        r.markDelivered(Instant.now());
        return r;
    }

    private static MessageReceipt seen(String user) {
        MessageReceipt r = new MessageReceipt(1L, user);
        r.markSeen(Instant.now());
        return r;
    }

    @Test
    void noReceiptsMeansSent() {
        assertThat(ReceiptStatus.of(List.of())).isEqualTo("SENT");
        assertThat(ReceiptStatus.seenBy(List.of())).isEmpty();
    }

    @Test
    void oneDeliveryMeansDelivered() {
        assertThat(ReceiptStatus.of(List.of(delivered("bob")))).isEqualTo("DELIVERED");
    }

    @Test
    void oneSeenMeansSeenEvenIfOthersOnlyReceivedIt() {
        assertThat(ReceiptStatus.of(List.of(delivered("bob"), seen("carol")))).isEqualTo("SEEN");
    }

    @Test
    void seenByListsOnlyPeopleWhoSawItSorted() {
        List<MessageReceipt> all = List.of(seen("zed"), delivered("bob"), seen("amy"));

        assertThat(ReceiptStatus.seenBy(all)).containsExactly("amy", "zed");
    }

    @Test
    void seeingAMessageAlsoCountsAsDelivery() {
        MessageReceipt r = new MessageReceipt(1L, "bob");

        r.markSeen(Instant.now());

        assertThat(r.getDeliveredAt()).isNotNull();
        assertThat(r.getSeenAt()).isNotNull();
    }

    @Test
    void timestampsAreSetOnlyOnce() {
        MessageReceipt r = new MessageReceipt(1L, "bob");
        Instant first = Instant.parse("2026-01-01T00:00:00Z");

        r.markDelivered(first);
        r.markDelivered(Instant.parse("2026-02-02T00:00:00Z"));

        assertThat(r.getDeliveredAt()).isEqualTo(first);
    }
}
