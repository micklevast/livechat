package com.vishal.livechat.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Registers the password hasher in the DI container (like services.AddSingleton<IPasswordHasher>).
 * BCrypt is deliberately slow and salts every hash, so the same password gives a different hash
 * each time and brute-forcing a stolen database is expensive. Strength 10 is the usual default;
 * tests use the minimum (4) to stay fast.
 */
@Configuration
public class PasswordConfig {

    @Bean
    public PasswordEncoder passwordEncoder(@Value("${livechat.auth.bcrypt-strength}") int strength) {
        return new BCryptPasswordEncoder(strength);
    }
}
