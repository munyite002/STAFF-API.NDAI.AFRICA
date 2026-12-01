package com.ndai.staff.leave;

import com.ndai.staff.common.TenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "leave_requests")
public class LeaveRequest extends TenantEntity {

    public enum Status { DRAFT, PENDING, APPROVED, REJECTED, CANCELLED }

    public enum Step { MANAGER, HR }

    @Column(name = "employee_id", nullable = false, updatable = false)
    UUID employeeId;
    @Column(name = "leave_type_id", nullable = false, updatable = false)
    UUID leaveTypeId;
    @Column(name = "start_date", nullable = false)
    LocalDate startDate;
    @Column(name = "end_date", nullable = false)
    LocalDate endDate;
    @Column(name = "start_half", nullable = false)
    boolean startHalf;
    @Column(name = "end_half", nullable = false)
    boolean endHalf;
    @Column(nullable = false)
    BigDecimal days;
    String reason;
    @Column(name = "reliever_id")
    UUID relieverId;
    String handover;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    Status status = Status.PENDING;
    /** Comma-separated steps, copied at submit so later type changes don't affect it. */
    @Column(nullable = false)
    String chain;
    @Enumerated(EnumType.STRING)
    @Column(name = "current_step")
    Step currentStep;
    @Column(name = "decided_at")
    Instant decidedAt;
    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt = Instant.now();
    @Version
    int version;
    /** LV-21: the end date before a recall. */
    @Column(name = "original_end")
    LocalDate originalEnd;
    @Column(name = "recalled_at")
    Instant recalledAt;

    public UUID getEmployeeId() { return employeeId; }
    public UUID getLeaveTypeId() { return leaveTypeId; }
    public LocalDate getStartDate() { return startDate; }
    public LocalDate getEndDate() { return endDate; }
    public boolean isStartHalf() { return startHalf; }
    public boolean isEndHalf() { return endHalf; }
    public Status getStatus() { return status; }

    /** Half-day leave on this date, if any: true for a half day, false for a full day. Null if not covered. */
    public Boolean halfOn(LocalDate date) {
        if (date.isBefore(startDate) || date.isAfter(endDate)) return null;
        return (date.equals(startDate) && startHalf) || (date.equals(endDate) && endHalf);
    }
}
