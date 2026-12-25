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
 * The clock is injectable so tests do not need to sleep.
 */
@Component
public class RateLimiter {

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
        Deque<Long> window = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (window) {
            while (!window.isEmpty() && now - window.peekFirst() >= windowMs) {
                window.pollFirst();
            }
            if (window.size() >= maxEvents) {
                return false;
            }
            window.addLast(now);
            return true;
        }
    }
}
