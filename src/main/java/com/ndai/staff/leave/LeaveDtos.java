package com.ndai.staff.leave;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ndai.staff.leave.LeaveRecords.Approval;
import com.ndai.staff.leave.LeaveRecords.EntryType;
import com.ndai.staff.leave.LeaveRecords.LedgerEntry;
import com.ndai.staff.leave.LeaveType.ApprovalChain;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

final class LeaveDtos {

    private LeaveDtos() {
    }

    // ---------- Types ----------
    record LeaveTypeRequest(@NotBlank @Size(max = 80) String name,
                            @NotBlank @Pattern(regexp = "^[A-Z0-9_]{2,20}$") String code,
                            @Pattern(regexp = "^#[0-9a-fA-F]{6}$") String color,
                            @Min(0) @Max(100) int paidPct,
                            @DecimalMin("0") BigDecimal monthlyAccrual,
                            @DecimalMin("0") BigDecimal yearlyGrant,
                            boolean unlimited, boolean countsWeekends, boolean countsHolidays,
                            boolean allowNegative, @DecimalMin("0") BigDecimal maxNegative,
                            boolean allowDuringProbation, @Min(0) @Max(365) int minNoticeDays,
                            @NotNull ApprovalChain approvalChain, boolean active) {
    }

    record LeaveTypeResponse(UUID id, String name, String code, String color, int paidPct, BigDecimal monthlyAccrual,
                             BigDecimal yearlyGrant, boolean unlimited, boolean countsWeekends, boolean countsHolidays,
                             boolean allowNegative, BigDecimal maxNegative, boolean allowDuringProbation,
                             int minNoticeDays, ApprovalChain approvalChain, boolean active) {
        static LeaveTypeResponse of(LeaveType t) {
            return new LeaveTypeResponse(t.getId(), t.name, t.code, t.color, t.paidPct, t.monthlyAccrual, t.yearlyGrant,
                    t.unlimited, t.countsWeekends, t.countsHolidays, t.allowNegative, t.maxNegative,
                    t.allowDuringProbation, t.minNoticeDays, t.approvalChain, t.active);
        }
    }

    // ---------- Balances and ledger ----------
    /** LV-25. For unlimited types only pending and taken are meaningful; balance and available are null. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record BalanceResponse(UUID leaveTypeId, String code, String name, String color, boolean unlimited,
                           BigDecimal balance, BigDecimal pending, BigDecimal available, BigDecimal takenThisYear) {
    }

    record LedgerResponse(UUID id, UUID leaveTypeId, EntryType entryType, BigDecimal days, String period, UUID requestId,
                          String reason, Instant createdAt) {
        static LedgerResponse of(LedgerEntry l) {
            return new LedgerResponse(l.getId(), l.leaveTypeId, l.entryType, l.days, l.period, l.requestId, l.reason,
                    l.createdAt);
        }
    }

    record AdjustmentRequest(@NotNull UUID employeeId, @NotNull UUID leaveTypeId,
                             /** Steps of 0.5, between -60 and 60, not zero. */ @NotNull BigDecimal days,
                             @NotBlank @Size(min = 4, max = 500) String reason,
                             /** ADJUSTMENT (default) or OPENING_BALANCE when moving from spreadsheets. */ EntryType entryType) {
    }

    // ---------- Requests ----------
    record LeaveRequestInput(@NotNull UUID leaveTypeId, @NotNull LocalDate startDate, @NotNull LocalDate endDate,
                             boolean startHalf, boolean endHalf, @Size(max = 1000) String reason, UUID relieverId,
                             @Size(max = 2000) String handover) {
    }

    record Issue(String code, String message) {
    }

    /** What the request screen shows before submitting. errors block submit, warnings don't. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record PreviewResponse(BigDecimal days, BigDecimal balanceBefore, BigDecimal balanceAfter, List<Issue> errors,
                           List<Issue> warnings, List<LeaveRequest.Step> chain) {
    }

    record DecisionRequest(@Size(max = 1000) String comment) {
    }

    record ApprovalResponse(LeaveRequest.Step step, UUID approverId, String decision, String comment, Instant decidedAt) {
        static ApprovalResponse of(Approval a) {
            return new ApprovalResponse(a.step, a.approverId, a.decision, a.comment, a.decidedAt);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record LeaveRequestResponse(UUID id, UUID employeeId, String employeeName, UUID leaveTypeId, String leaveTypeCode,
                                String leaveTypeName, LocalDate startDate, LocalDate endDate, boolean startHalf,
                                boolean endHalf, BigDecimal days, String reason, UUID relieverId, String handover,
                                LeaveRequest.Status status, LeaveRequest.Step currentStep, Instant createdAt,
                                Instant decidedAt, List<ApprovalResponse> approvals, Permissions permissions) {
    }

    /** What the caller may do with this request, so the UI never recomputes the rules. */
    record Permissions(boolean canDecide, boolean canCancel) {
    }

    /** Calendar entry. leaveType is null for peers (D-13: leave type can be health data). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record CalendarEntry(UUID requestId, UUID employeeId, String employeeName, UUID departmentId, LocalDate startDate,
                         LocalDate endDate, boolean startHalf, boolean endHalf, LeaveRequest.Status status,
                         String leaveTypeCode, String color) {
    }

    record AccrualResult(String period, int accrualRows, int grantRows) {
    }
}
