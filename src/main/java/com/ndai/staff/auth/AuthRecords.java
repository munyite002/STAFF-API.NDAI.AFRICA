package com.ndai.staff.auth;

import com.ndai.staff.common.TenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Global auth tables (AC-02): refresh tokens, single-use tokens, recovery codes, privacy acknowledgements; plus API keys. */
public final class AuthRecords {

    private AuthRecords() {
    }

    /** AU-05/AU-06: 256-bit random, hashed at rest, rotated on every use; a family is one sign-in. */
    @Entity(name = "RefreshToken")
    @Table(name = "refresh_tokens")
    static class RefreshToken {
        @Id
        @GeneratedValue
        UUID id;
        @Column(name = "user_id", nullable = false)
        UUID userId;
        @Column(name = "membership_id", nullable = false)
        UUID membershipId;
        @Column(name = "family_id", nullable = false)
        UUID familyId;
        @Column(name = "token_hash", nullable = false)
        String tokenHash;
        @Column(name = "expires_at", nullable = false)
        Instant expiresAt;
        @Column(name = "revoked_at")
        Instant revokedAt;
        @Column(name = "replaced_at")
        Instant replacedAt;
        @Column(name = "user_agent")
        String userAgent;
        String ip;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    /** Invite (7 days), password reset (30 minutes), email verification. Single-use and hashed (AU-10). */
    @Entity(name = "AuthToken")
    @Table(name = "auth_tokens")
    static class AuthToken {
        @Id
        @GeneratedValue
        UUID id;
        @Column(nullable = false)
        String purpose;
        @Column(name = "token_hash", nullable = false)
        String tokenHash;
        @Column(name = "user_id")
        UUID userId;
        @Column(name = "organization_id")
        UUID orgId;
        @Column(name = "employee_id")
        UUID employeeId;
        @JdbcTypeCode(SqlTypes.ARRAY)
        @Column(columnDefinition = "text[]")
        String[] roles;
        @Column(name = "expires_at", nullable = false)
        Instant expiresAt;
        @Column(name = "used_at")
        Instant usedAt;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();

        boolean usable() {
            return usedAt == null && expiresAt.isAfter(Instant.now());
        }
    }

    @Entity(name = "RecoveryCode")
    @Table(name = "recovery_codes")
    static class RecoveryCode {
        @Id
        @GeneratedValue
        UUID id;
        @Column(name = "user_id", nullable = false)
        UUID userId;
        @Column(name = "code_hash", nullable = false)
        String codeHash;
        @Column(name = "used_at")
        Instant usedAt;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    @Entity(name = "PrivacyAck")
    @Table(name = "privacy_acknowledgements")
    public static class PrivacyAck {
        @Id
        @GeneratedValue
        UUID id;
        @Column(name = "user_id", nullable = false)
        UUID userId;
        @Column(name = "organization_id", nullable = false)
        UUID orgId;
        @Column(nullable = false)
        int version;
        String ip;
        @Column(name = "acknowledged_at", nullable = false)
        Instant acknowledgedAt = Instant.now();
    }

    /** OR-08: nsk_ + 32 random bytes, shown once, stored hashed with an 8-character prefix; scope attendance:write. */
    @Entity(name = "ApiKey")
    @Table(name = "api_keys")
    public static class ApiKey extends TenantEntity {
        @Column(nullable = false)
        String name;
        @Column(nullable = false)
        String prefix;
        @Column(name = "key_hash", nullable = false)
        String keyHash;
        @Column(nullable = false)
        String scopes = "attendance:write";
        @Column(name = "last_used_at")
        Instant lastUsedAt;
        @Column(name = "revoked_at")
        Instant revokedAt;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();

        public String getKeyHash() { return keyHash; }
        public boolean isRevoked() { return revokedAt != null; }
        public void touch() { lastUsedAt = Instant.now(); }
    }

    interface RefreshTokenRepo extends JpaRepository<RefreshToken, UUID> {
        Optional<RefreshToken> findByTokenHash(String tokenHash);

        List<RefreshToken> findByFamilyId(UUID familyId);

        List<RefreshToken> findByUserId(UUID userId);
    }

    interface AuthTokenRepo extends JpaRepository<AuthToken, UUID> {
        Optional<AuthToken> findByTokenHash(String tokenHash);

        List<AuthToken> findByPurposeAndEmployeeIdAndUsedAtIsNull(String purpose, UUID employeeId);

        List<AuthToken> findByPurposeAndOrgIdOrderByCreatedAtDesc(String purpose, UUID orgId);
    }

    interface RecoveryCodeRepo extends JpaRepository<RecoveryCode, UUID> {
        List<RecoveryCode> findByUserIdAndUsedAtIsNull(UUID userId);

        void deleteByUserId(UUID userId);
    }

    public interface PrivacyAckRepo extends JpaRepository<PrivacyAck, UUID> {
        @Query("select count(p) > 0 from PrivacyAck p where p.userId = :userId and p.orgId = :orgId and p.version = :version")
        boolean acknowledged(UUID userId, UUID orgId, int version);
    }

    public interface ApiKeyRepo extends JpaRepository<ApiKey, UUID> {
        /** Prefixes are unique across orgs, so the filter can find a key before any org is known. */
        Optional<ApiKey> findByPrefix(String prefix);

        List<ApiKey> findAllByOrderByCreatedAtDesc();
    }
}
