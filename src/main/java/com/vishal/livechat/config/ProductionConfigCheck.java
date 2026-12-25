package com.vishal.livechat.config;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Fails fast, with a readable message, when the app is started in the "prod" profile without the
 * settings it needs. Without this a missing database URL surfaces as a cryptic Hibernate or Hikari
 * error many lines deep, which is painful to debug on a hosting dashboard.
 */
public final class ProductionConfigCheck {

    static final List<String> REQUIRED = List.of("DB_URL", "DB_USER", "DB_PASSWORD", "LIVECHAT_JWT_SECRET");

    private ProductionConfigCheck() {
    }

    /** Throws IllegalStateException describing every problem. Does nothing outside the prod profile. */
    public static void verify(Map<String, String> env) {
        String profiles = env.getOrDefault("SPRING_PROFILES_ACTIVE", "");
        boolean prod = Arrays.stream(profiles.split(",")).map(String::trim).anyMatch("prod"::equals);
        if (!prod) {
            return;
        }
        List<String> missing = REQUIRED.stream()
                .filter(name -> env.get(name) == null || env.get(name).isBlank())
                .toList();
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Cannot start in the 'prod' profile. Missing environment variables: "
                    + String.join(", ", missing) + ". See the README section 'Deploy for free'.");
        }
        if (!env.get("DB_URL").startsWith("jdbc:postgresql://")) {
            throw new IllegalStateException("DB_URL must be a JDBC URL such as "
                    + "jdbc:postgresql://HOST/DATABASE?sslmode=require (not the postgresql:// URL some providers show).");
        }
        if (env.get("LIVECHAT_JWT_SECRET").getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("LIVECHAT_JWT_SECRET must be at least 32 characters long.");
        }
    }
}
