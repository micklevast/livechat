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

/** Issues and verifies HS256-signed JWTs whose subject is the username. */
@Service
public class TokenService {

    private final byte[] secret;
    private final Duration ttl;

    @Autowired   // two constructors exist: this one is the one Spring should call
    public TokenService(@Value("${livechat.jwt.secret}") String secret,
                        @Value("${livechat.jwt.ttl-hours}") long ttlHours) {
        this(secret, Duration.ofHours(ttlHours));
    }

    public TokenService(String secret, Duration ttl) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < 32) {
            throw new IllegalStateException("livechat.jwt.secret must be at least 32 bytes");
        }
        this.secret = bytes;
        this.ttl = ttl;
    }

    public String issue(String username) {
        try {
            Instant now = Instant.now();
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .subject(username)
                    .issueTime(Date.from(now))
                    .expirationTime(Date.from(now.plus(ttl)))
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
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm())
                    || !jwt.verify(new MACVerifier(secret))) {
                return Optional.empty();
            }
            Date expires = jwt.getJWTClaimsSet().getExpirationTime();
            if (expires == null || expires.before(new Date())) {
                return Optional.empty();
            }
            return Optional.ofNullable(jwt.getJWTClaimsSet().getSubject());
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
