package com.ndai.staff.leave;

import com.ndai.staff.common.TenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Append-only leave records. */
final class LeaveRecords {

    private LeaveRecords() {
    }

    enum EntryType { ACCRUAL, GRANT, OPENING_BALANCE, ADJUSTMENT, TAKEN, REFUND, CARRY_FORWARD, EXPIRY }

    /** LV-01: balances are the sum of these rows; nothing is ever updated or deleted. */
    @Entity
    @Immutable
    @Table(name = "leave_ledger")
    static class LedgerEntry extends TenantEntity {
        @Column(name = "employee_id", nullable = false)
        UUID employeeId;
        @Column(name = "leave_type_id", nullable = false)
        UUID leaveTypeId;
        @Enumerated(EnumType.STRING)
        @Column(name = "entry_type", nullable = false)
        EntryType entryType;
        @Column(nullable = false)
        BigDecimal days;
        /** YYYY-MM, or YYYY for yearly grants. */
        @Column(nullable = false)
        String period;
        @Column(name = "request_id")
        UUID requestId;
        String reason;
        @Column(name = "actor_id")
        UUID actorId;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();

        protected LedgerEntry() {
        }

        LedgerEntry(UUID employeeId, UUID leaveTypeId, EntryType entryType, BigDecimal days, String period,
                    UUID requestId, String reason, UUID actorId) {
            this.employeeId = employeeId;
            this.leaveTypeId = leaveTypeId;
            this.entryType = entryType;
            this.days = days;
            this.period = period;
            this.requestId = requestId;
            this.reason = reason;
            this.actorId = actorId;
        }
    }

    @Entity
    @Immutable
    @Table(name = "leave_approvals")
    static class Approval extends TenantEntity {
        @Column(name = "request_id", nullable = false)
        UUID requestId;
        @Enumerated(EnumType.STRING)
        @Column(nullable = false)
        LeaveRequest.Step step;
        @Column(name = "approver_id", nullable = false)
        UUID approverId;
        /** APPROVED or REJECTED. */
        @Column(nullable = false)
        String decision;
        String comment;
        @Column(name = "decided_at", nullable = false)
        Instant decidedAt = Instant.now();
    }
}
