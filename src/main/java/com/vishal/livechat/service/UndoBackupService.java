package com.vishal.livechat.service;

import com.vishal.livechat.repo.MessageRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Makes message deletions final. When a message is deleted its text is kept for the undo window
 * (default 60 seconds); this job then erases that copy from the database.
 *
 * To avoid waking the (free) database for nothing, the job only does work while a deletion happened
 * recently. It also runs once after startup to clear copies left over from before a restart.
 */
@Service
public class UndoBackupService {

    private final MessageRepository messages;
    private final TransactionTemplate tx;
    private final Duration window;
    private final AtomicLong lastDeletionMillis = new AtomicLong(System.currentTimeMillis());   // "pending" right after startup

    public UndoBackupService(MessageRepository messages, TransactionTemplate tx,
                             @Value("${livechat.limits.undo-window-seconds:60}") long windowSeconds) {
        this.messages = messages;
        this.tx = tx;
        this.window = Duration.ofSeconds(windowSeconds);
    }

    public Duration window() {
        return window;
    }

    /** Called whenever a message is deleted, so the job knows there is something to erase soon. */
    public void noteDeletion() {
        lastDeletionMillis.set(System.currentTimeMillis());
    }

    @Scheduled(initialDelayString = "${livechat.limits.undo-sweep-initial-ms:10000}",
            fixedDelayString = "${livechat.limits.undo-sweep-ms:15000}")
    public void sweep() {
        sweep(Instant.now());
    }

    /** Erases undo copies older than the window. Returns how many were erased. */
    public int sweep(Instant now) {
        boolean pending = System.currentTimeMillis() - lastDeletionMillis.get() < window.toMillis() + 30_000;
        if (!pending) {
            return 0;
        }
        Integer erased = tx.execute(status -> messages.eraseUndoCopiesBefore(now.minus(window)));
        return erased == null ? 0 : erased;
    }
}
