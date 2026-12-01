package com.ndai.staff.attendance;

import com.ndai.staff.common.TenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Attendance tables and their repositories. */
final class AttendanceRecords {

    private AttendanceRecords() {
    }

    /** Raw clock events. Never edited or deleted (AT-18). Time is always the server's (AT-01). */
    @Entity
    @Immutable
    @Table(name = "attendance_punches")
    static class Punch extends TenantEntity {
        @Column(name = "employee_id", nullable = false)
        UUID employeeId;
        @Column(nullable = false)
        Instant ts;
        /** IN or OUT. */
        @Column(nullable = false)
        String direction;
        /** WEB for now; DEVICE and IMPORT later. */
        @Column(nullable = false)
        String source;
        String ip;
        BigDecimal lat;
        BigDecimal lng;
        @Column(name = "device_id")
        UUID deviceId;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();

        boolean isIn() {
            return "IN".equals(direction);
        }
    }

    @Entity
    @Table(name = "absence_notices")
    static class AbsenceNotice extends TenantEntity {
        @Column(name = "employee_id", nullable = false)
        UUID employeeId;
        @Column(nullable = false)
        LocalDate date;
        /** SICK, EMERGENCY or OTHER. */
        @Column(nullable = false)
        String reason;
        String note;
        @Column(name = "submitted_at", nullable = false)
        Instant submittedAt = Instant.now();
        @Column(name = "submitted_by", nullable = false)
        UUID submittedBy;
        @Column(name = "reclassified_reason")
        String reclassifiedReason;
        @Column(name = "converted_request_id")
        UUID convertedRequestId;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    /** A closed month for the whole org. */
    @Entity
    @Table(name = "attendance_periods")
    static class ClosedPeriod extends TenantEntity {
        @Column(nullable = false)
        String period;
        @Column(name = "closed_at", nullable = false)
        Instant closedAt = Instant.now();
        @Column(name = "closed_by", nullable = false)
        UUID closedBy;
    }

    /** Snapshot per person, written when a month is closed. Feeds reviews and payroll. */
    @Entity
    @Table(name = "attendance_months")
    static class MonthSnapshot extends TenantEntity {
        @Column(name = "employee_id", nullable = false)
        UUID employeeId;
        @Column(nullable = false)
        String period;
        @Column(name = "expected_days", nullable = false)
        BigDecimal expectedDays;
        @Column(name = "present_days", nullable = false)
        BigDecimal presentDays;
        @Column(name = "absent_with_notice", nullable = false)
        int absentWithNotice;
        @Column(name = "absent_no_notice", nullable = false)
        int absentNoNotice;
        @Column(name = "late_days", nullable = false)
        int lateDays;
        @Column(name = "attendance_pct")
        BigDecimal attendancePct;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    interface PunchRepository extends JpaRepository<Punch, UUID> {
        Optional<Punch> findTopByEmployeeIdOrderByTsDesc(UUID employeeId);

        boolean existsByEmployeeIdAndTsAndSource(UUID employeeId, Instant ts, String source);

        List<Punch> findByEmployeeIdInAndTsBetweenOrderByTs(Collection<UUID> employeeIds, Instant from, Instant to);
    }

    interface AbsenceNoticeRepository extends JpaRepository<AbsenceNotice, UUID> {
        List<AbsenceNotice> findByEmployeeIdInAndDateBetweenOrderByDate(Collection<UUID> employeeIds, LocalDate from,
                                                                       LocalDate to);
    }

    interface ClosedPeriodRepository extends JpaRepository<ClosedPeriod, UUID> {
        Optional<ClosedPeriod> findByPeriod(String period);
    }

    interface MonthSnapshotRepository extends JpaRepository<MonthSnapshot, UUID> {
        List<MonthSnapshot> findByPeriod(String period);

        void deleteByPeriod(String period);
    }
}
