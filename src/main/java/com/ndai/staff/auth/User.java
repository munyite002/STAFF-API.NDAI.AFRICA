package com.ndai.staff.auth;

import com.ndai.staff.common.FieldCrypto;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** Global login. One user can be a member of several organizations. */
@Entity
@Table(name = "users")
public class User {

    @Id
    @GeneratedValue
    private UUID id;

    @Column(nullable = false)
    private String email;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Convert(converter = FieldCrypto.Encrypted.class)
    @Column(name = "totp_secret")
    String totpSecret;

    @Convert(converter = FieldCrypto.Encrypted.class)
    @Column(name = "totp_pending_secret")
    String totpPendingSecret;

    @Column(name = "totp_enabled", nullable = false)
    boolean totpEnabled;

    @Column(name = "totp_last_step")
    Long totpLastStep;

    @Column(name = "failed_attempts", nullable = false)
    int failedAttempts;

    @Column(name = "locked_until")
    Instant lockedUntil;

    @Column(name = "email_verified_at")
    Instant emailVerifiedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    protected User() {
    }

    public User(String email, String passwordHash) {
        this.email = email.trim().toLowerCase();
        this.passwordHash = passwordHash;
    }

    public UUID getId() { return id; }
    public String getEmail() { return email; }
    public String getPasswordHash() { return passwordHash; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }
    public boolean isTotpEnabled() { return totpEnabled; }
}
