package com.vishal.livechat.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** A registered user. Only the BCrypt hash of the password is stored, never the password. */
@Entity
@Table(name = "user_account")
public class UserAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The casing the person registered with; this is the name shown in chat and put in the token. */
    @Column(nullable = false, length = 20)
    private String username;

    /** Lower-case copy used for uniqueness and lookups. */
    @Column(name = "username_lower", nullable = false, unique = true, length = 20)
    private String usernameLower;

    @Column(name = "password_hash", nullable = false, length = 100)
    private String passwordHash;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    /** BCrypt hash of the recovery code (never the code itself). Null until a code has been issued. */
    @Column(name = "recovery_hash", length = 100)
    private String recoveryHash;

    @Column(name = "recovery_created_at")
    private Instant recoveryCreatedAt;

    @Column(name = "password_changed_at")
    private Instant passwordChangedAt;

    protected UserAccount() {
    }

    public UserAccount(String username, String usernameLower, String passwordHash) {
        this.username = username;
        this.usernameLower = usernameLower;
        this.passwordHash = passwordHash;
        this.createdAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public String getUsername() {
        return username;
    }

    public String getUsernameLower() {
        return usernameLower;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public String getRecoveryHash() {
        return recoveryHash;
    }

    public void setRecoveryHash(String hash) {
        this.recoveryHash = hash;
        this.recoveryCreatedAt = Instant.now();
    }

    public void setPasswordHash(String hash) {
        this.passwordHash = hash;
        this.passwordChangedAt = Instant.now();
    }

    public Instant getPasswordChangedAt() {
        return passwordChangedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
