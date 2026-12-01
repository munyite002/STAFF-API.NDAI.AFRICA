package com.ndai.staff.employee;

import com.ndai.staff.common.TenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Small records that hang off an employee, with their repositories. */
final class EmployeeChildren {

    private EmployeeChildren() {
    }

    @Entity
    @Table(name = "emergency_contacts")
    static class EmergencyContact extends TenantEntity {
        @Column(name = "employee_id", nullable = false, updatable = false)
        UUID employeeId;
        @Column(nullable = false)
        String name;
        @Column(nullable = false)
        String relationship;
        @Column(nullable = false)
        String phone;
        @Column(name = "alt_phone")
        String altPhone;
        @Column(name = "is_primary", nullable = false)
        boolean primary;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    @Entity
    @Table(name = "next_of_kin")
    static class NextOfKin extends TenantEntity {
        @Column(name = "employee_id", nullable = false, updatable = false)
        UUID employeeId;
        @Column(nullable = false)
        String name;
        @Column(nullable = false)
        String relationship;
        String phone;
        @Column(name = "share_pct", nullable = false)
        BigDecimal sharePct;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    /** Append-only history of status changes (PE-05). */
    @Entity
    @Immutable
    @Table(name = "employment_status_history")
    static class StatusChange extends TenantEntity {
        @Column(name = "employee_id", nullable = false)
        UUID employeeId;
        @Enumerated(EnumType.STRING)
        @Column(name = "from_status", nullable = false)
        EmployeeStatus fromStatus;
        @Enumerated(EnumType.STRING)
        @Column(name = "to_status", nullable = false)
        EmployeeStatus toStatus;
        @Column(name = "effective_date", nullable = false)
        LocalDate effectiveDate;
        String reason;
        @Column(name = "actor_id", nullable = false)
        UUID actorId;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    interface EmergencyContactRepository extends JpaRepository<EmergencyContact, UUID> {
        List<EmergencyContact> findByEmployeeIdOrderByCreatedAt(UUID employeeId);
    }

    interface NextOfKinRepository extends JpaRepository<NextOfKin, UUID> {
        List<NextOfKin> findByEmployeeIdOrderByCreatedAt(UUID employeeId);

        void deleteByEmployeeId(UUID employeeId);
    }

    interface StatusChangeRepository extends JpaRepository<StatusChange, UUID> {
        List<StatusChange> findByEmployeeIdOrderByCreatedAtDesc(UUID employeeId);
    }
}
