package com.ndai.staff.lifecycle;

import com.ndai.staff.common.TenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AssetRepository extends JpaRepository<AssetRepository.Asset, UUID> {

    /** LC-06: one holder at a time; the history is in asset_assignments. */
    @Entity(name = "Asset")
    @Table(name = "assets")
    class Asset extends TenantEntity {
        @Column(nullable = false)
        String name;
        @Column(nullable = false)
        String tag;
        String serial;
        String category;
        String condition;
        /** AVAILABLE, ASSIGNED, WRITTEN_OFF */
        @Column(nullable = false)
        String status = "AVAILABLE";
        @Column(name = "assigned_to")
        UUID assignedTo;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
        @Version
        int version;
    }

    @Query("select count(a) > 0 from Asset a where a.assignedTo = :employeeId and a.status = 'ASSIGNED'")
    boolean existsByAssignedTo(UUID employeeId);

    @Query("select a from Asset a where a.id = :id")
    Optional<Asset> findInOrg(UUID id);

    List<Asset> findAllByOrderByTag();

    List<Asset> findByAssignedToInOrderByTag(Collection<UUID> employeeIds);
}
