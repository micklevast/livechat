package com.vishal.livechat.service;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Sliding-window limiter: at most {@code maxEvents} per key within {@code windowMs}.
 * The clock is injectable so tests do not need to sleep. Also used (as a plain object, not the
 * Spring bean) to count failed logins per username.
 */
@Component
public class RateLimiter {

    private static final int CLEANUP_THRESHOLD = 10_000;

    private final int maxEvents;
    private final long windowMs;
    private final LongSupplier clock;
    private final Map<String, Deque<Long>> hits = new ConcurrentHashMap<>();

    @Autowired   // tells Spring which constructor to use (there are two)
    public RateLimiter(@Value("${livechat.rate-limit.max-messages}") int maxEvents,
                       @Value("${livechat.rate-limit.window-ms}") long windowMs) {
        this(maxEvents, windowMs, System::currentTimeMillis);
    }

    public RateLimiter(int maxEvents, long windowMs, LongSupplier clock) {
        this.maxEvents = maxEvents;
        this.windowMs = windowMs;
        this.clock = clock;
    }

    /** Returns true and records the event if allowed; false if the key is over the limit. */
    public boolean tryAcquire(String key) {
        long now = clock.getAsLong();
        if (hits.size() > CLEANUP_THRESHOLD) {
            removeIdleKeys(now);   // keeps the map from growing without bound
        }
        Deque<Long> window = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (window) {
            prune(window, now);
            if (window.size() >= maxEvents) {
                return false;
            }
            window.addLast(now);
            return true;
        }
    }

    /** True if the key is currently at its limit. Does not record anything. */
    public boolean isBlocked(String key) {
        Deque<Long> window = hits.get(key);
        if (window == null) {
            return false;
        }
        synchronized (window) {
            prune(window, clock.getAsLong());
            return window.size() >= maxEvents;
        }
    }

    /** Forgets everything recorded for the key (for example after a successful login). */
    public void clear(String key) {
        hits.remove(key);
    }

    private void prune(Deque<Long> window, long now) {
        while (!window.isEmpty() && now - window.peekFirst() >= windowMs) {
            window.pollFirst();
        }
    }

    private void removeIdleKeys(long now) {
        hits.entrySet().removeIf(entry -> {
            synchronized (entry.getValue()) {
                prune(entry.getValue(), now);
                return entry.getValue().isEmpty();
            }
        });
    }
}
