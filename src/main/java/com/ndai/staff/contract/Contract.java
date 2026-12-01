package com.ndai.staff.contract;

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
@Table(name = "contracts")
public class Contract extends TenantEntity {

    public enum Type {
        PERMANENT, FIXED_TERM, CASUAL, INTERN, CONSULTANT;

        /** PE-12: these need an end date. */
        public boolean needsEndDate() {
            return this == FIXED_TERM || this == INTERN || this == CONSULTANT;
        }
    }

    @Column(name = "employee_id", nullable = false, updatable = false)
    UUID employeeId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    Type type;
    @Column(name = "start_date", nullable = false)
    LocalDate startDate;
    @Column(name = "end_date")
    LocalDate endDate;
    @Column(name = "probation_months", nullable = false)
    int probationMonths;
    @Column(name = "probation_end_date")
    LocalDate probationEndDate;
    @Column(name = "probation_extended_to")
    LocalDate probationExtendedTo;
    @Column(name = "notice_days", nullable = false)
    int noticeDays = 30;
    @Column(name = "basic_pay")
    BigDecimal basicPay;
    @Column(nullable = false)
    String currency = "KES";
    @Column(name = "pay_frequency", nullable = false)
    String payFrequency = "MONTHLY";
    @Column(name = "document_id")
    UUID documentId;
    @Column(name = "is_current", nullable = false)
    boolean current = true;
    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt = Instant.now();
    @Version
    int version;

    /** When probation ends now: the extension if there is one. */
    public LocalDate probationEnds() {
        return probationExtendedTo != null ? probationExtendedTo : probationEndDate;
    }

    public UUID getEmployeeId() { return employeeId; }
    public Type getType() { return type; }
    public LocalDate getStartDate() { return startDate; }
    public LocalDate getEndDate() { return endDate; }
    public BigDecimal getBasicPay() { return basicPay; }
    public String getCurrency() { return currency; }
    public int getNoticeDays() { return noticeDays; }
}
