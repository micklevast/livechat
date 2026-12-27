package com.vishal.livechat.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class TokenServiceTest {

    private static final String SECRET = "unit-test-secret-unit-test-secret-1234";

    private final TokenService service = new TokenService(SECRET, Duration.ofHours(1));

    @Test
    void issuedTokenVerifiesToTheSameUser() {
        String token = service.issue("alice");

        assertThat(service.verify(token)).contains("alice");
    }

    @Test
    void tamperedTokenIsRejected() {
        String token = service.issue("alice");
        String tampered = token.substring(0, token.length() - 2) + (token.endsWith("AA") ? "BB" : "AA");

        assertThat(service.verify(tampered)).isEmpty();
    }

    @Test
    void tokenSignedWithAnotherSecretIsRejected() {
        TokenService other = new TokenService("another-secret-another-secret-123456", Duration.ofHours(1));

        assertThat(service.verify(other.issue("alice"))).isEmpty();
    }

    @Test
    void expiredTokenIsRejected() {
        TokenService shortLived = new TokenService(SECRET, Duration.ofSeconds(-5));

        assertThat(service.verify(shortLived.issue("alice"))).isEmpty();
    }

    @Test
    void aValidTokenCanBeSwappedForAFreshOneForTheSameUser() {
        String token = service.issue("alice");

        String fresh = service.refresh(token).orElseThrow();

        assertThat(service.verify(fresh)).contains("alice");
    }

    @Test
    void refreshingIsRefusedOnceTheOriginalLoginIsTooOld() {
        // a service that only allows sessions of at most -1 seconds: every login is already "too old"
        TokenService strict = new TokenService(SECRET, Duration.ofHours(1), Duration.ofSeconds(-1));

        assertThat(strict.refresh(strict.issue("alice"))).isEmpty();
    }

    @Test
    void refreshingKeepsTheOriginalLoginTimeSoASessionCannotBeExtendedForever() {
        TokenService limited = new TokenService(SECRET, Duration.ofHours(1), Duration.ofHours(1));
        String first = limited.issue("alice");
        String second = limited.refresh(first).orElseThrow();
        String third = limited.refresh(second).orElseThrow();   // still within the hour since the first login

        assertThat(limited.verify(third)).contains("alice");
    }

    @Test
    void invalidTokensCannotBeRefreshed() {
        TokenService other = new TokenService("another-secret-another-secret-123456", Duration.ofHours(1));
        String expired = new TokenService(SECRET, Duration.ofSeconds(-5)).issue("alice");

        assertThat(service.refresh("garbage")).isEmpty();
        assertThat(service.refresh(null)).isEmpty();
        assertThat(service.refresh(other.issue("alice"))).isEmpty();
        assertThat(service.refresh(expired)).isEmpty();
    }

    @Test
    void garbageAndNullAreRejected() {
        assertThat(service.verify("not-a-jwt")).isEmpty();
        assertThat(service.verify("")).isEmpty();
        assertThat(service.verify(null)).isEmpty();
    }

    @Test
    void shortSecretIsRefused() {
        assertThatThrownBy(() -> new TokenService("short", Duration.ofHours(1)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void bearerHeaderIsParsed() {
        assertThat(TokenService.bearer("Bearer abc.def")).isEqualTo("abc.def");
        assertThat(TokenService.bearer("bearer abc")).isEqualTo("abc");
        assertThat(TokenService.bearer("Basic abc")).isNull();
        assertThat(TokenService.bearer(null)).isNull();
    }
}
