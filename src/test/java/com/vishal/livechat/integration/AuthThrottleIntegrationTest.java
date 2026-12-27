package com.vishal.livechat.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Checks the per-network limits end to end. The app is told to trust one proxy, and each "client" is
 * simulated by sending a different X-Forwarded-For header, like a hosting proxy would add.
 * Limits here are small on purpose: 2 registrations per hour and 8 login attempts per 10 minutes per network.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "livechat.auth.bcrypt-strength=4",
        "livechat.auth.register-per-ip-per-hour=2",
        "livechat.auth.login-per-ip-per-10min=8",
        "livechat.proxy.hops=1"
})
class AuthThrottleIntegrationTest {

    private static final String PASSWORD = "correct-horse-1";

    @Value("${local.server.port}")
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> post(String path, String username, String password, String forwardedFor) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .header("X-Forwarded-For", forwardedFor)
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void accountCreationIsLimitedPerNetworkButNotForOthers() throws Exception {
        assertThat(post("/api/register", "throttle_a1", PASSWORD, "198.51.100.1").statusCode()).isEqualTo(201);
        assertThat(post("/api/register", "throttle_a2", PASSWORD, "198.51.100.1").statusCode()).isEqualTo(201);

        HttpResponse<String> blocked = post("/api/register", "throttle_a3", PASSWORD, "198.51.100.1");
        assertThat(blocked.statusCode()).isEqualTo(429);
        assertThat(blocked.body()).contains("RATE_LIMITED");

        // another network is unaffected
        assertThat(post("/api/register", "throttle_b1", PASSWORD, "198.51.100.2").statusCode()).isEqualTo(201);
    }

    @Test
    void aForgedForwardedForAddressDoesNotEscapeTheLimit() throws Exception {
        post("/api/register", "forge_a1", PASSWORD, "198.51.100.10");
        post("/api/register", "forge_a2", PASSWORD, "198.51.100.10");

        // the caller invents a different first entry, but the trusted proxy appended the real address last
        HttpResponse<String> forged = post("/api/register", "forge_a3", PASSWORD, "9.9.9.9, 198.51.100.10");

        assertThat(forged.statusCode()).isEqualTo(429);
    }

    @Test
    void loginAttemptsAreLimitedPerNetwork() throws Exception {
        // different names, so the per-account lockout is not what stops us
        for (int i = 0; i < 8; i++) {
            assertThat(post("/api/login", "nobody_" + i, PASSWORD, "198.51.100.20").statusCode()).isEqualTo(401);
        }

        assertThat(post("/api/login", "nobody_9", PASSWORD, "198.51.100.20").statusCode()).isEqualTo(429);
        assertThat(post("/api/login", "nobody_9", PASSWORD, "198.51.100.21").statusCode()).isEqualTo(401);   // other network: normal answer
    }

    @Test
    void aStrangerGuessingPasswordsCannotLockTheRealOwnerOut() throws Exception {
        assertThat(post("/api/register", "victim_user", PASSWORD, "198.51.100.30").statusCode()).isEqualTo(201);

        for (int i = 0; i < 5; i++) {
            assertThat(post("/api/login", "victim_user", "wrong-guess-" + i, "198.51.100.31").statusCode()).isEqualTo(401);
        }
        // the attacker's network is now locked out for that account, even with the right password...
        assertThat(post("/api/login", "victim_user", PASSWORD, "198.51.100.31").statusCode()).isEqualTo(429);
        // ...but the owner, from their own network, logs in normally
        assertThat(post("/api/login", "victim_user", PASSWORD, "198.51.100.30").statusCode()).isEqualTo(200);
    }
}
