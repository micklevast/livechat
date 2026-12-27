package com.vishal.livechat.service;

import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Per-network limits on creating accounts and logging in, to stop mass sign-ups and password
 * guessing from one place. The key is the client IP address as worked out by {@link ClientIpResolver}.
 * (A failed-password lockout per name and network lives in {@link AccountService}.)
 */
@Component
public class AuthThrottle {

    private final RateLimiter registrations;
    private final RateLimiter logins;

    @Autowired
    public AuthThrottle(@Value("${livechat.auth.register-per-ip-per-hour}") int registerMax,
                        @Value("${livechat.auth.login-per-ip-per-10min}") int loginMax) {
        this(registerMax, loginMax, System::currentTimeMillis);
    }

    public AuthThrottle(int registerMax, int loginMax, LongSupplier clock) {
        this.registrations = new RateLimiter(registerMax, 60 * 60_000L, clock);
        this.logins = new RateLimiter(loginMax, 10 * 60_000L, clock);
    }

    /** Counts one registration attempt from this network; throws 429 when over the limit. */
    public void checkRegister(String clientIp) {
        if (!registrations.tryAcquire(clientIp)) {
            throw ChatException.tooMany("Too many accounts created from your network. Try again later.");
        }
    }

    /** Counts one login attempt from this network; throws 429 when over the limit. */
    public void checkLogin(String clientIp) {
        if (!logins.tryAcquire(clientIp)) {
            throw ChatException.tooMany("Too many login attempts from your network. Try again in a few minutes.");
        }
    }
}
