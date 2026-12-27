package com.vishal.livechat.service;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Issues and verifies HS256-signed JWTs whose subject is the username.
 *
 * Tokens are short-lived (default 2 hours). A page can swap a still-valid token for a fresh one
 * ("sliding session"), but only until the original login is older than {@code maxSessionAge}
 * (default 24 hours), so a stolen token cannot be refreshed forever. The original login time is
 * kept in the "auth_time" claim.
 */
@Service
public class TokenService {

    private static final String AUTH_TIME = "auth_time";

    private final byte[] secret;
    private final Duration ttl;
    private final Duration maxSessionAge;

    @Autowired   // several constructors exist: this one is the one Spring should call
    public TokenService(@Value("${livechat.jwt.secret}") String secret,
                        @Value("${livechat.jwt.ttl-hours}") long ttlHours,
                        @Value("${livechat.jwt.max-session-hours}") long maxSessionHours) {
        this(secret, Duration.ofHours(ttlHours), Duration.ofHours(maxSessionHours));
    }

    public TokenService(String secret, Duration ttl) {
        this(secret, ttl, Duration.ofHours(24));
    }

    public TokenService(String secret, Duration ttl, Duration maxSessionAge) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < 32) {
            throw new IllegalStateException("livechat.jwt.secret must be at least 32 bytes");
        }
        this.secret = bytes;
        this.ttl = ttl;
        this.maxSessionAge = maxSessionAge;
    }

    public String issue(String username) {
        return issue(username, Instant.now());
    }

    private String issue(String username, Instant authTime) {
        try {
            Instant now = Instant.now();
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .subject(username)
                    .issueTime(Date.from(now))
                    .expirationTime(Date.from(now.plus(ttl)))
                    .claim(AUTH_TIME, authTime.getEpochSecond())
                    .build();
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
            jwt.sign(new MACSigner(secret));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException("Could not sign token", e);
        }
    }

    /** Returns the username if the token is well-formed, correctly signed and not expired. */
    public Optional<String> verify(String token) {
        return validClaims(token).map(JWTClaimsSet::getSubject);
    }

    /**
     * Swaps a valid token for a fresh one with a new expiry. Refuses once the original login is older
     * than the maximum session age. Returns empty if the token is invalid or the session is too old.
     */
    public Optional<String> refresh(String token) {
        return validClaims(token).flatMap(claims -> {
            try {
                Long authSeconds = claims.getLongClaim(AUTH_TIME);
                Instant authTime = authSeconds == null ? Instant.EPOCH : Instant.ofEpochSecond(authSeconds);
                if (Instant.now().isAfter(authTime.plus(maxSessionAge))) {
                    return Optional.<String>empty();
                }
                return Optional.of(issue(claims.getSubject(), authTime));
            } catch (ParseException e) {
                return Optional.<String>empty();
            }
        });
    }

    private Optional<JWTClaimsSet> validClaims(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm())
                    || !jwt.verify(new MACVerifier(secret))) {
                return Optional.empty();
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            Date expires = claims.getExpirationTime();
            if (expires == null || expires.before(new Date()) || claims.getSubject() == null) {
                return Optional.empty();
            }
            return Optional.of(claims);
        } catch (ParseException | JOSEException e) {
            return Optional.empty();
        }
    }

    /** Extracts the token from an "Authorization: Bearer xxx" header value. */
    public static String bearer(String headerValue) {
        if (headerValue != null && headerValue.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return headerValue.substring(7).trim();
        }
        return null;
    }
}
