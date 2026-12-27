package com.vishal.livechat.service;

import com.vishal.livechat.domain.Room;
import com.vishal.livechat.repo.MessageReceiptRepository;
import com.vishal.livechat.repo.MessageRepository;
import com.vishal.livechat.repo.RoomRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Deletes old messages so the free 1 GB database never fills up.
 *
 * Rules: a message is removed only if it is older than the retention period AND it is not one of the
 * newest {@code keepNewest} messages of its channel (so a quiet channel never looks empty). Accounts and
 * channels are never touched. Work is done in small batches, each in its own transaction.
 *
 * The job runs one minute after startup and then every few hours: the free host sleeps when idle, so a
 * "once a night" schedule could be missed every single day.
 */
@Service
public class RetentionService {

    private static final Logger log = LoggerFactory.getLogger(RetentionService.class);

    private final MessageRepository messages;
    private final MessageReceiptRepository receipts;
    private final RoomRepository rooms;
    private final TransactionTemplate tx;
    private final boolean enabled;
    private final int days;
    private final int keepNewest;
    private final int batchSize;

    public RetentionService(MessageRepository messages, MessageReceiptRepository receipts, RoomRepository rooms,
                            TransactionTemplate tx,
                            @Value("${livechat.retention.enabled:true}") boolean enabled,
                            @Value("${livechat.retention.days:90}") int days,
                            @Value("${livechat.retention.keep-newest-per-room:50}") int keepNewest,
                            @Value("${livechat.retention.batch-size:500}") int batchSize) {
        this.messages = messages;
        this.receipts = receipts;
        this.rooms = rooms;
        this.tx = tx;
        this.enabled = enabled;
        this.days = days;
        this.keepNewest = keepNewest;
        this.batchSize = batchSize;
    }

    @Scheduled(initialDelayString = "${livechat.retention.initial-delay-ms:60000}",
            fixedDelayString = "${livechat.retention.interval-ms:21600000}")
    public void scheduledRun() {
        if (!enabled) {
            return;
        }
        try {
            purge(Instant.now());
        } catch (RuntimeException e) {
            log.warn("Retention clean-up failed; it will retry at the next run", e);
        }
    }

    /** Deletes what is expired as of {@code now}; returns the number of messages removed. */
    public int purge(Instant now) {
        Instant cutoff = now.minus(Duration.ofDays(days));
        int total = 0;
        for (Room room : rooms.findAll()) {
            total += purgeRoom(room.getId(), cutoff);
        }
        if (total > 0) {
            log.info("Retention: deleted {} message(s) older than {} days", total, days);
        }
        return total;
    }

    private int purgeRoom(Long roomId, Instant cutoff) {
        // Everything with an id >= protectedFrom is among the newest N and stays.
        List<Long> newest = messages.findNewestIds(roomId, PageRequest.of(0, keepNewest));
        if (newest.size() < keepNewest) {
            return 0;   // fewer than N messages: nothing may be deleted
        }
        long protectedFrom = newest.get(newest.size() - 1);
        int deleted = 0;
        while (true) {
            Integer batch = tx.execute(status -> {
                List<Long> ids = messages.findPurgeableIds(roomId, protectedFrom, cutoff, PageRequest.of(0, batchSize));
                if (ids.isEmpty()) {
                    return 0;
                }
                receipts.deleteByMessageIds(ids);
                messages.deleteAllByIdInBatch(ids);
                return ids.size();
            });
            if (batch == null || batch == 0) {
                return deleted;
            }
            deleted += batch;
        }
    }
}
