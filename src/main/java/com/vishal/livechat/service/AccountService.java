package com.vishal.livechat.service;

import com.vishal.livechat.domain.UserAccount;
import com.vishal.livechat.repo.AccountRepository;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Registration and password login.
 * - Usernames are unique ignoring case, and a configurable list of names is reserved.
 * - Passwords are stored only as BCrypt hashes.
 * - A wrong username and a wrong password give the same error, and unknown users still cost one
 *   BCrypt comparison, so neither the message nor the response time reveals which names exist.
 * - After too many failed attempts for a name, that name is locked for a while (even for the
 *   right password), which makes online password guessing impractical.
 */
@Service
public class AccountService {

    /** BCrypt only uses the first 72 BYTES of a password. */
    private static final int MAX_PASSWORD_BYTES = 72;

    private final AccountRepository accounts;
    private final PasswordEncoder encoder;
    private final Set<String> reserved;
    private final RateLimiter failedLogins;       // per name AND network, so a stranger cannot lock you out
    private final RateLimiter failedLoginsPerName; // generous ceiling per name across all networks
    private final String dummyHash;

    public AccountService(AccountRepository accounts, PasswordEncoder encoder,
                          @Value("${livechat.auth.reserved-usernames}") String reservedUsernames,
                          @Value("${livechat.auth.max-failed-logins}") int maxFailedLogins,
                          @Value("${livechat.auth.lockout-minutes}") long lockoutMinutes) {
        this.accounts = accounts;
        this.encoder = encoder;
        this.reserved = Arrays.stream(reservedUsernames.split(","))
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
        this.failedLogins = new RateLimiter(maxFailedLogins, lockoutMinutes * 60_000L);
        // Stops a guesser spread over many networks: 6x the per-network allowance within an hour.
        this.failedLoginsPerName = new RateLimiter(maxFailedLogins * 6, 60 * 60_000L);
        this.dummyHash = encoder.encode("not-a-real-password-used-only-for-timing");
    }

    @Transactional
    public UserAccount register(String username, String password) {
        String key = lower(username);
        if (reserved.contains(key)) {
            throw ChatException.badRequest("USERNAME_RESERVED", "'" + username + "' is reserved. Pick another name.");
        }
        if (tooLong(password)) {
            throw ChatException.badRequest("PASSWORD_TOO_LONG", "Password must be at most 72 bytes");
        }
        if (accounts.existsByUsernameLower(key)) {
            throw ChatException.conflict("ACCOUNT_EXISTS", "That username is already registered");
        }
        try {
            return accounts.saveAndFlush(new UserAccount(username, key, encoder.encode(password)));
        } catch (DataIntegrityViolationException raced) {
            // two people registered the same name at the same moment; the database unique key decided
            throw ChatException.conflict("ACCOUNT_EXISTS", "That username is already registered");
        }
    }

    /** Returns the account if the credentials are right, otherwise throws the same error for every failure. */
    @Transactional(readOnly = true)
    public UserAccount authenticate(String username, String password, String clientIp) {
        String key = lower(username);
        String networkKey = key + "|" + clientIp;
        if (failedLogins.isBlocked(networkKey) || failedLoginsPerName.isBlocked(key)) {
            throw ChatException.tooMany("Too many failed attempts. Try again later.");
        }
        UserAccount account = accounts.findByUsernameLower(key).orElse(null);
        // Always do one BCrypt comparison, even for unknown users, so timing does not give them away.
        String hash = account != null ? account.getPasswordHash() : dummyHash;
        boolean matches = !tooLong(password) && encoder.matches(password, hash);
        if (account == null || !matches) {
            failedLogins.tryAcquire(networkKey);   // counts one failure from this network
            failedLoginsPerName.tryAcquire(key);   // and one against the name overall
            throw ChatException.invalidCredentials();
        }
        failedLogins.clear(networkKey);
        return account;
    }

    /** Same as above for callers that have no network address (tests, tools). */
    public UserAccount authenticate(String username, String password) {
        return authenticate(username, password, "unknown");
    }

    @Transactional(readOnly = true)
    public boolean exists(String username) {
        return accounts.existsByUsernameLower(lower(username));
    }

    private static boolean tooLong(String password) {
        return password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES;
    }

    private static String lower(String username) {
        return username.toLowerCase(Locale.ROOT);
    }
}
