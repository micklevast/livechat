package com.vishal.livechat.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class RateLimiterTest {

    private final AtomicLong now = new AtomicLong(1_000);   // fake clock, no sleeping needed

    @Test
    void allowsUpToTheLimitThenBlocks() {
        RateLimiter limiter = new RateLimiter(3, 1_000, now::get);

        assertThat(limiter.tryAcquire("alice")).isTrue();
        assertThat(limiter.tryAcquire("alice")).isTrue();
        assertThat(limiter.tryAcquire("alice")).isTrue();
        assertThat(limiter.tryAcquire("alice")).isFalse();
    }

    @Test
    void allowsAgainAfterTheWindowPasses() {
        RateLimiter limiter = new RateLimiter(1, 1_000, now::get);

        assertThat(limiter.tryAcquire("alice")).isTrue();
        assertThat(limiter.tryAcquire("alice")).isFalse();

        now.addAndGet(1_000);
        assertThat(limiter.tryAcquire("alice")).isTrue();
    }

    @Test
    void usersAreLimitedIndependently() {
        RateLimiter limiter = new RateLimiter(1, 1_000, now::get);

        assertThat(limiter.tryAcquire("alice")).isTrue();
        assertThat(limiter.tryAcquire("bob")).isTrue();
        assertThat(limiter.tryAcquire("alice")).isFalse();
    }
}
