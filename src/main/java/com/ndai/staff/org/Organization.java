package com.ndai.staff.org;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Tenant root (global table). Also holds the org's settings: one work schedule for everyone. */
@Entity
@Table(name = "organizations")
public class Organization {

    @Id
    @GeneratedValue
    private UUID id;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false, unique = true)
    private String slug;

    @Column(nullable = false)
    private String timezone = "Africa/Nairobi";

    @Column(nullable = false)
    private String currency = "KES";

    @Column(name = "employee_number_prefix", nullable = false)
    private String employeeNumberPrefix = "EMP";

    @Column(name = "employee_counter", nullable = false)
    private int employeeCounter;

    // SPEC-ASSUMPTION: one org-wide schedule instead of effective-dated per-employee schedules (OR-04).
    @Column(name = "work_days", nullable = false)
    private String workDays = "MONDAY,TUESDAY,WEDNESDAY,THURSDAY,FRIDAY";

    @Column(name = "work_start", nullable = false)
    private LocalTime workStart = LocalTime.of(8, 0);

    @Column(name = "work_end", nullable = false)
    private LocalTime workEnd = LocalTime.of(17, 0);

    @Column(name = "grace_minutes", nullable = false)
    private int graceMinutes = 15;

    @Column(name = "half_day_minutes", nullable = false)
    private int halfDayMinutes = 240;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    /** Unused annual days carried into a new leave year (D-01). */
    @Column(name = "carry_forward_cap", nullable = false)
    private java.math.BigDecimal carryForwardCap = java.math.BigDecimal.TEN;
    @Column(name = "carry_forward_expiry_months", nullable = false)
    private int carryForwardExpiryMonths = 6;
    /** Suggested leave payout = days x basic pay / divisor (PE-10). */
    @Column(name = "payout_divisor", nullable = false)
    private int payoutDivisor = 22;
    /** Team clash warning when more than this % of a department is away (LV-12). */
    @Column(name = "max_concurrent_out_pct", nullable = false)
    private int maxConcurrentOutPct = 30;
    /** Who does "IT" checklist tasks (D-11). Null: Org Admins. */
    @Column(name = "it_assignee_id")
    private UUID itAssigneeId;
    /** Adds the hr_reviewed step to new review cycles. */
    @Column(name = "review_calibration", nullable = false)
    private boolean reviewCalibration;
    @Column(name = "privacy_notice_version", nullable = false)
    private int privacyNoticeVersion = 1;
    @Column(name = "privacy_notice_text", nullable = false)
    private String privacyNoticeText;
    @Column(name = "hosting_region")
    private String hostingRegion;
    /** Exited people may be anonymized this many years after their last day (PR-08). */
    @Column(name = "retention_years", nullable = false)
    private int retentionYears = 7;
    @Column(name = "birthday_posts", nullable = false)
    private boolean birthdayPosts = true;

    public java.math.BigDecimal getCarryForwardCap() { return carryForwardCap; }
    public void setCarryForwardCap(java.math.BigDecimal v) { this.carryForwardCap = v; }
    public int getCarryForwardExpiryMonths() { return carryForwardExpiryMonths; }
    public void setCarryForwardExpiryMonths(int v) { this.carryForwardExpiryMonths = v; }
    public int getPayoutDivisor() { return payoutDivisor; }
    public void setPayoutDivisor(int v) { this.payoutDivisor = v; }
    public int getMaxConcurrentOutPct() { return maxConcurrentOutPct; }
    public void setMaxConcurrentOutPct(int v) { this.maxConcurrentOutPct = v; }
    public UUID getItAssigneeId() { return itAssigneeId; }
    public void setItAssigneeId(UUID v) { this.itAssigneeId = v; }
    public boolean isReviewCalibration() { return reviewCalibration; }
    public void setReviewCalibration(boolean v) { this.reviewCalibration = v; }
    public int getPrivacyNoticeVersion() { return privacyNoticeVersion; }
    public String getPrivacyNoticeText() { return privacyNoticeText; }
    /** A new notice text gets a new version, so everyone acknowledges it again. */
    public void setPrivacyNoticeText(String text) {
        if (!text.equals(privacyNoticeText)) {
            privacyNoticeText = text;
            privacyNoticeVersion++;
        }
    }
    public String getHostingRegion() { return hostingRegion; }
    public void setHostingRegion(String v) { this.hostingRegion = v; }
    public int getRetentionYears() { return retentionYears; }
    public void setRetentionYears(int v) { this.retentionYears = v; }
    public boolean isBirthdayPosts() { return birthdayPosts; }
    public void setBirthdayPosts(boolean v) { this.birthdayPosts = v; }

    protected Organization() {
    }

    public Organization(String name, String slug) {
        this.name = name;
        this.slug = slug;
        this.privacyNoticeText = "We process your personal data to run employment: payroll, leave, attendance, performance "
                + "and legal obligations under Kenyan law. Only people who need it can see it, and you can export your data at any time.";
    }

    /** PE-01: call with the org row locked; numbers are never reused. */
    public String nextEmployeeNumber() {
        employeeCounter++;
        return "%s-%04d".formatted(employeeNumberPrefix, employeeCounter);
    }

    public ZoneId zone() {
        return ZoneId.of(timezone);
    }

    public LocalDate today() {
        return LocalDate.now(zone());
    }

    public Set<DayOfWeek> workDaySet() {
        return Arrays.stream(workDays.split(",")).map(String::trim).map(DayOfWeek::valueOf)
                .collect(Collectors.toCollection(() -> EnumSet.noneOf(DayOfWeek.class)));
    }

    public void setWorkDaySet(Set<DayOfWeek> days) {
        this.workDays = days.stream().sorted().map(DayOfWeek::name).collect(Collectors.joining(","));
    }

    public UUID getId() { return id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getSlug() { return slug; }
    public String getTimezone() { return timezone; }
    public void setTimezone(String timezone) { this.timezone = timezone; }
    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }
    public String getEmployeeNumberPrefix() { return employeeNumberPrefix; }
    public void setEmployeeNumberPrefix(String prefix) { this.employeeNumberPrefix = prefix; }
    public LocalTime getWorkStart() { return workStart; }
    public void setWorkStart(LocalTime workStart) { this.workStart = workStart; }
    public LocalTime getWorkEnd() { return workEnd; }
    public void setWorkEnd(LocalTime workEnd) { this.workEnd = workEnd; }
    public int getGraceMinutes() { return graceMinutes; }
    public void setGraceMinutes(int graceMinutes) { this.graceMinutes = graceMinutes; }
    public int getHalfDayMinutes() { return halfDayMinutes; }
    public void setHalfDayMinutes(int halfDayMinutes) { this.halfDayMinutes = halfDayMinutes; }
}
