package com.ndai.staff.files;

import com.ndai.staff.common.TenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.UUID;

/** A physical upload. Documents, policies and imports point at it. */
@Entity
@Table(name = "files")
public class StoredFile extends TenantEntity {

    /** Random, never derived from the file name (DO-02). */
    @Column(name = "storage_key", nullable = false, updatable = false)
    String storageKey;
    @Column(nullable = false)
    String filename;
    @Column(nullable = false)
    String mime;
    @Column(nullable = false)
    long size;
    @Column(nullable = false)
    String sha256;
    @Column(name = "uploaded_by")
    UUID uploadedBy;
    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt = Instant.now();

    public String getFilename() { return filename; }
    public String getMime() { return mime; }
    public long getSize() { return size; }
    public String getSha256() { return sha256; }

    public interface Repo extends JpaRepository<StoredFile, UUID> {
    }
}
