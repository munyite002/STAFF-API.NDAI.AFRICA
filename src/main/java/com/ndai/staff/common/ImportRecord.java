package com.ndai.staff.common;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** An upload preview waiting for commit (attendance CSV, review scoresheet). Expires after 24 hours (RV-29). */
@Entity(name = "ImportRecord")
@Table(name = "imports")
public class ImportRecord extends TenantEntity {

    public static final Duration TTL = Duration.ofHours(24);

    /** ATTENDANCE or REVIEW */
    @Column(nullable = false)
    public String kind;
    /** PREVIEW, COMMITTED, EXPIRED */
    @Column(nullable = false)
    public String status = "PREVIEW";
    /** JSON of the preview and, after commit, the log. */
    @Column(nullable = false)
    public String payload;
    @Column(name = "file_id")
    public UUID fileId;
    @Column(name = "created_by")
    public UUID createdBy;
    @Column(name = "created_at", nullable = false, updatable = false)
    public Instant createdAt = Instant.now();
    @Column(name = "committed_at")
    public Instant committedAt;

    public boolean expired() {
        return "PREVIEW".equals(status) && createdAt.plus(TTL).isBefore(Instant.now());
    }

    public interface Repo extends JpaRepository<ImportRecord, UUID> {
        @Query("select i from ImportRecord i where i.id = :id")
        Optional<ImportRecord> findInOrg(UUID id);
    }
}
