package com.vishal.livechat.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class AuthThrottleTest {

    private final AtomicLong now = new AtomicLong(1_000);

    @Test
    void registrationsFromOneNetworkAreLimitedPerHour() {
        AuthThrottle throttle = new AuthThrottle(2, 100, now::get);

        assertThatCode(() -> throttle.checkRegister("1.1.1.1")).doesNotThrowAnyException();
        assertThatCode(() -> throttle.checkRegister("1.1.1.1")).doesNotThrowAnyException();
        assertThatThrownBy(() -> throttle.checkRegister("1.1.1.1"))
                .isInstanceOfSatisfying(ChatException.class, e -> assertThat429(e));
    }

    @Test
    void anotherNetworkIsNotAffected() {
        AuthThrottle throttle = new AuthThrottle(1, 100, now::get);
        throttle.checkRegister("1.1.1.1");

        assertThatCode(() -> throttle.checkRegister("2.2.2.2")).doesNotThrowAnyException();
    }

    @Test
    void theRegistrationAllowanceComesBackAfterAnHour() {
        AuthThrottle throttle = new AuthThrottle(1, 100, now::get);
        throttle.checkRegister("1.1.1.1");
        assertThatThrownBy(() -> throttle.checkRegister("1.1.1.1")).isInstanceOf(ChatException.class);

        now.addAndGet(60 * 60_000L);

        assertThatCode(() -> throttle.checkRegister("1.1.1.1")).doesNotThrowAnyException();
    }

    @Test
    void loginAttemptsAreLimitedPerTenMinutesAndIndependentOfRegistrations() {
        AuthThrottle throttle = new AuthThrottle(1, 3, now::get);

        for (int i = 0; i < 3; i++) {
            throttle.checkLogin("1.1.1.1");
        }
        assertThatThrownBy(() -> throttle.checkLogin("1.1.1.1")).isInstanceOf(ChatException.class);
        assertThatCode(() -> throttle.checkRegister("1.1.1.1")).doesNotThrowAnyException();   // separate counters

        now.addAndGet(10 * 60_000L);
        assertThatCode(() -> throttle.checkLogin("1.1.1.1")).doesNotThrowAnyException();
    }

    private static void assertThat429(ChatException e) {
        org.assertj.core.api.Assertions.assertThat(e.getStatus().value()).isEqualTo(429);
        org.assertj.core.api.Assertions.assertThat(e.getCode()).isEqualTo("RATE_LIMITED");
    }
}
