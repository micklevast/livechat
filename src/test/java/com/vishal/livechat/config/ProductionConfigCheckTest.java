package com.vishal.livechat.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ProductionConfigCheckTest {

    private static Map<String, String> validProdEnv() {
        Map<String, String> env = new HashMap<>();
        env.put("SPRING_PROFILES_ACTIVE", "prod");
        env.put("DB_URL", "jdbc:postgresql://host.example.com/livechat?sslmode=require");
        env.put("DB_USER", "app");
        env.put("DB_PASSWORD", "secret");
        env.put("LIVECHAT_JWT_SECRET", "x".repeat(40));
        return env;
    }

    @Test
    void completeProdSettingsPass() {
        assertThatCode(() -> ProductionConfigCheck.verify(validProdEnv())).doesNotThrowAnyException();
    }

    @Test
    void nothingIsCheckedOutsideTheProdProfile() {
        assertThatCode(() -> ProductionConfigCheck.verify(Map.of())).doesNotThrowAnyException();
        assertThatCode(() -> ProductionConfigCheck.verify(Map.of("SPRING_PROFILES_ACTIVE", "dev"))).doesNotThrowAnyException();
    }

    @Test
    void prodAmongSeveralProfilesStillCounts() {
        Map<String, String> env = Map.of("SPRING_PROFILES_ACTIVE", "metrics, prod");

        assertThatThrownBy(() -> ProductionConfigCheck.verify(env)).hasMessageContaining("DB_URL");
    }

    @Test
    void everyMissingVariableIsNamedInOneMessage() {
        Map<String, String> env = Map.of("SPRING_PROFILES_ACTIVE", "prod");

        assertThatThrownBy(() -> ProductionConfigCheck.verify(env))
                .hasMessageContaining("DB_URL")
                .hasMessageContaining("DB_USER")
                .hasMessageContaining("DB_PASSWORD")
                .hasMessageContaining("LIVECHAT_JWT_SECRET");
    }

    @Test
    void blankValuesCountAsMissing() {
        Map<String, String> env = validProdEnv();
        env.put("DB_PASSWORD", "   ");

        assertThatThrownBy(() -> ProductionConfigCheck.verify(env)).hasMessageContaining("DB_PASSWORD");
    }

    @Test
    void aNonJdbcUrlGetsAHelpfulMessage() {
        Map<String, String> env = validProdEnv();
        env.put("DB_URL", "postgresql://user:pw@host/db");

        assertThatThrownBy(() -> ProductionConfigCheck.verify(env)).hasMessageContaining("jdbc:postgresql://");
    }

    @Test
    void aShortJwtSecretIsRefused() {
        Map<String, String> env = validProdEnv();
        env.put("LIVECHAT_JWT_SECRET", "too-short");

        assertThatThrownBy(() -> ProductionConfigCheck.verify(env)).hasMessageContaining("at least 32");
    }
}
