package com.ndai.staff.leave;

import com.ndai.staff.common.TenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "leave_types")
public class LeaveType extends TenantEntity {

    /** Who approves, in order. */
    public enum ApprovalChain { MANAGER, HR, MANAGER_HR }

    @Column(nullable = false)
    String name;
    @Column(nullable = false)
    String code;
    String color;
    @Column(name = "paid_pct", nullable = false)
    int paidPct = 100;
    /** Days earned each month (annual leave). Null: doesn't accrue. */
    @Column(name = "monthly_accrual")
    BigDecimal monthlyAccrual;
    /** Days granted each calendar year, not carried over (sick, compassionate). */
    @Column(name = "yearly_grant")
    BigDecimal yearlyGrant;
    /** No balance: approval only (unpaid, maternity, paternity). */
    @Column(nullable = false)
    boolean unlimited;
    @Column(name = "counts_weekends", nullable = false)
    boolean countsWeekends;
    @Column(name = "counts_holidays", nullable = false)
    boolean countsHolidays;
    @Column(name = "allow_negative", nullable = false)
    boolean allowNegative;
    @Column(name = "max_negative", nullable = false)
    BigDecimal maxNegative = BigDecimal.ZERO;
    @Column(name = "allow_during_probation", nullable = false)
    boolean allowDuringProbation = true;
    @Column(name = "min_notice_days", nullable = false)
    int minNoticeDays;
    @Enumerated(EnumType.STRING)
    @Column(name = "approval_chain", nullable = false)
    ApprovalChain approvalChain = ApprovalChain.MANAGER_HR;
    @Column(nullable = false)
    boolean active = true;
    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt = Instant.now();

    public String getName() { return name; }
    public String getCode() { return code; }
    public String getColor() { return color; }
}
