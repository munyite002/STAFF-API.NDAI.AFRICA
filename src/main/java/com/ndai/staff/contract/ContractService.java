package com.ndai.staff.contract;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ndai.staff.audit.AuditService;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.Pdf;
import com.ndai.staff.common.TenantEntity;
import com.ndai.staff.documents.DocumentService;
import com.ndai.staff.documents.EmployeeDocument;
import com.ndai.staff.employee.Employee;
import com.ndai.staff.employee.EmployeeService;
import com.ndai.staff.employee.EmployeeStatus;
import com.ndai.staff.inbox.Event;
import com.ndai.staff.inbox.InboxService;
import com.ndai.staff.inbox.InboxService.NewTask;
import com.ndai.staff.inbox.TaskType;
import com.ndai.staff.leave.LeaveBalances;
import com.ndai.staff.lifecycle.ChecklistService;
import com.ndai.staff.org.Organization;
import com.ndai.staff.org.OrganizationRepository;
import com.ndai.staff.security.CurrentUser;
import com.ndai.staff.security.Role;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class ContractService {

    // ---------- Records ----------
    @Entity
    @Table(name = "probation_recommendations")
    static class Recommendation extends TenantEntity {
        @Column(name = "contract_id", nullable = false)
        UUID contractId;
        @Column(name = "recommended_by", nullable = false)
        UUID recommendedBy;
        @Column(nullable = false)
        String decision;
        String comment;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    @Entity
    @Table(name = "exits")
    static class ExitRecord extends TenantEntity {
        @Column(name = "employee_id", nullable = false)
        UUID employeeId;
        @Column(name = "exit_type", nullable = false)
        String exitType;
        String reason;
        @Column(name = "last_working_day", nullable = false)
        LocalDate lastWorkingDay;
        @Column(name = "rehire_eligible", nullable = false)
        boolean rehireEligible;
        @Column(name = "final_leave_days")
        BigDecimal finalLeaveDays;
        @Column(name = "suggested_payout")
        BigDecimal suggestedPayout;
        String notes;
        @Column(name = "created_by")
        UUID createdBy;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    interface RecommendationRepo extends JpaRepository<Recommendation, UUID> {
        List<Recommendation> findByContractIdOrderByCreatedAtDesc(UUID contractId);
    }

    interface ExitRepo extends JpaRepository<ExitRecord, UUID> {
        Optional<ExitRecord> findByEmployeeId(UUID employeeId);
    }

    // ---------- DTOs ----------
    record ContractRequest(@NotNull Contract.Type type, @NotNull LocalDate startDate, LocalDate endDate,
                           @Min(0) @Max(12) int probationMonths, @Min(0) @Max(365) Integer noticeDays,
                           @DecimalMin("0") BigDecimal basicPay, @Pattern(regexp = "^[A-Z]{3}$") String currency,
                           @Pattern(regexp = "MONTHLY|WEEKLY|DAILY|HOURLY") String payFrequency, UUID documentId) {
    }

    record ContractPatch(LocalDate endDate, @Min(0) @Max(365) Integer noticeDays, @DecimalMin("0") BigDecimal basicPay,
                         @Pattern(regexp = "^[A-Z]{3}$") String currency,
                         @Pattern(regexp = "MONTHLY|WEEKLY|DAILY|HOURLY") String payFrequency, UUID documentId) {
    }

    /** basicPay only for HR, Org Admin, Finance and the person themselves. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ContractResponse(UUID id, UUID employeeId, Contract.Type type, LocalDate startDate, LocalDate endDate,
                            int probationMonths, LocalDate probationEndDate, LocalDate probationExtendedTo,
                            int noticeDays, BigDecimal basicPay, String currency, String payFrequency, UUID documentId,
                            boolean current, List<String> warnings) {
    }

    record RecommendationRequest(@NotNull @Pattern(regexp = "CONFIRM|EXTEND|TERMINATE") String decision,
                                 @NotBlank @Size(min = 3, max = 1000) String comment) {
    }

    record ExtendRequest(@Min(1) @Max(12) int months, @NotBlank @Size(min = 3, max = 500) String reason) {
    }

    record ExitRequest(@NotNull @Pattern(regexp = "RESIGNATION|TERMINATION|END_OF_CONTRACT|RETIREMENT|DEATH|ABSCONDED") String exitType,
                       @Size(max = 1000) String reason, @NotNull LocalDate lastWorkingDay, boolean rehireEligible,
                       @Size(max = 2000) String notes) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ExitResponse(UUID employeeId, String exitType, String reason, LocalDate lastWorkingDay, boolean rehireEligible,
                        BigDecimal finalLeaveDays, BigDecimal suggestedPayout, String notes, Instant createdAt) {
    }

    private static final int MAX_PROBATION_MONTHS = 6; // D-18: warn above this

    private final ContractRepository contracts;
    private final RecommendationRepo recommendations;
    private final ExitRepo exits;
    private final EmployeeService employees;
    private final DocumentService documents;
    private final InboxService inbox;
    private final LeaveBalances leave;
    private final ChecklistService checklists;
    private final OrganizationRepository orgs;
    private final AuditService audit;

    ContractService(ContractRepository contracts, RecommendationRepo recommendations, ExitRepo exits,
                    EmployeeService employees, DocumentService documents, InboxService inbox, LeaveBalances leave,
                    ChecklistService checklists, OrganizationRepository orgs, AuditService audit) {
        this.contracts = contracts;
        this.recommendations = recommendations;
        this.exits = exits;
        this.employees = employees;
        this.documents = documents;
        this.inbox = inbox;
        this.leave = leave;
        this.checklists = checklists;
        this.orgs = orgs;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    List<ContractResponse> list(UUID employeeId) {
        employees.requireInScope(employeeId, true);
        return contracts.findByEmployeeIdOrderByStartDateDesc(employeeId).stream().map(c -> response(c, List.of())).toList();
    }

    /** A new current contract; the previous one stops being current (PE-12). */
    @Transactional
    ContractResponse create(UUID employeeId, ContractRequest r) {
        Employee e = employees.require(employeeId);
        if (CurrentUser.get().isSelf(employeeId)) throw ApiException.selfAction();
        validateDates(r.type(), r.startDate(), r.endDate());
        contracts.findCurrent(employeeId).ifPresent(old -> old.current = false);
        contracts.flush();
        Contract c = new Contract();
        c.employeeId = e.getId();
        c.type = r.type();
        c.startDate = r.startDate();
        c.endDate = r.endDate();
        c.probationMonths = r.probationMonths();
        // PE-13: calendar months, clamped to month end (31 Aug + 6 = 28 Feb). plusMonths does exactly that.
        c.probationEndDate = r.probationMonths() > 0 ? r.startDate().plusMonths(r.probationMonths()) : null;
        if (r.noticeDays() != null) c.noticeDays = r.noticeDays();
        c.basicPay = r.basicPay();
        if (r.currency() != null) c.currency = r.currency();
        if (r.payFrequency() != null) c.payFrequency = r.payFrequency();
        c.documentId = r.documentId();
        contracts.saveAndFlush(c);
        audit.record("contract.create", "contract", c.getId(), c.type.name());
        List<String> warnings = r.probationMonths() > MAX_PROBATION_MONTHS
                ? List.of("Probation over " + MAX_PROBATION_MONTHS + " months may exceed the Employment Act limit") : List.of();
        return response(c, warnings);
    }

    /** For the careers module: the contract from an accepted offer. */
    @Transactional
    public UUID createForHire(UUID employeeId, Contract.Type type, LocalDate startDate, LocalDate endDate, int probationMonths,
                              BigDecimal basicPay, String currency) {
        return create(employeeId, new ContractRequest(type, startDate, endDate, probationMonths, null, basicPay, currency, null, null)).id();
    }

    @Transactional
    ContractResponse patch(UUID contractId, ContractPatch p) {
        Contract c = contract(contractId);
        if (CurrentUser.get().isSelf(c.employeeId)) throw ApiException.selfAction();
        if (p.endDate() != null) {
            validateDates(c.type, c.startDate, p.endDate());
            c.endDate = p.endDate();
        }
        if (p.noticeDays() != null) c.noticeDays = p.noticeDays();
        if (p.basicPay() != null) c.basicPay = p.basicPay();
        if (p.currency() != null) c.currency = p.currency();
        if (p.payFrequency() != null) c.payFrequency = p.payFrequency();
        if (p.documentId() != null) c.documentId = p.documentId();
        audit.record("contract.update", "contract", c.getId(), null);
        return response(c, List.of());
    }

    /** The manager's view before HR decides. Completes the manager's probation task and hands it to HR. */
    @Transactional
    void recommend(UUID contractId, RecommendationRequest r) {
        CurrentUser u = CurrentUser.get();
        Contract c = contract(contractId);
        Employee e = employees.require(c.employeeId);
        if (u.isSelf(e.getId())) throw ApiException.selfAction();
        if (!EmployeeService.isDirectReport(e, u) && !u.isHr()) throw ApiException.notFound("Contract");
        if (e.getStatus() != EmployeeStatus.PROBATION) throw ApiException.conflict("INVALID_TRANSITION", "This person isn't on probation");
        Recommendation rec = new Recommendation();
        rec.contractId = c.getId();
        rec.recommendedBy = u.requireEmployeeId();
        rec.decision = r.decision();
        rec.comment = r.comment().trim();
        recommendations.save(rec);
        inbox.completeTasks("contract", c.getId(), TaskType.PROBATION);
        inbox.task(NewTask.forRole("HR", TaskType.PROBATION, "Probation decision for " + e.displayName()
                        + " (manager recommends " + r.decision().toLowerCase() + ")", "/people/" + e.getId(), "contract", c.getId(), e.getId())
                .due(c.probationEnds()));
        audit.record("probation.recommend", "contract", c.getId(), r.decision());
    }

    /** PE-06: confirms, stores a confirmation letter, completes the probation tasks. */
    @Transactional
    ContractResponse confirm(UUID contractId) {
        Contract c = contract(contractId);
        Employee e = employees.require(c.employeeId);
        if (e.getStatus() != EmployeeStatus.PROBATION) throw ApiException.conflict("INVALID_TRANSITION", "This person isn't on probation");
        Organization org = orgs.require(CurrentUser.get().orgId());
        employees.transition(e.getId(), EmployeeStatus.ACTIVE, org.today(), null, "Probation confirmed");
        byte[] letter = Pdf.letter(org.getName(), "Confirmation of employment", List.of(
                org.today().format(DateTimeFormatter.ofPattern("d MMMM yyyy")),
                "Dear " + e.getFirstName() + ",",
                "We are pleased to confirm that you have completed your probation period and your employment is confirmed with effect from "
                        + org.today().format(DateTimeFormatter.ofPattern("d MMMM yyyy")) + ".",
                "All other terms of your contract dated " + c.startDate.format(DateTimeFormatter.ofPattern("d MMMM yyyy")) + " remain the same.",
                "Yours sincerely,", org.getName()));
        documents.attachGenerated(e.getId(), EmployeeDocument.Category.CONFIRMATION_LETTER, "Confirmation letter", letter, false, true);
        // SPEC-ASSUMPTION: leave accrues normally during probation (no locked bucket), so there is nothing to release.
        inbox.completeTasks("contract", c.getId());
        audit.record("probation.confirm", "contract", c.getId(), null);
        return response(c, List.of());
    }

    /** PE-07: extending past the limit warns, it doesn't block. */
    @Transactional
    ContractResponse extend(UUID contractId, ExtendRequest r) {
        Contract c = contract(contractId);
        Employee e = employees.require(c.employeeId);
        if (e.getStatus() != EmployeeStatus.PROBATION) throw ApiException.conflict("INVALID_TRANSITION", "This person isn't on probation");
        LocalDate base = c.probationEnds() != null ? c.probationEnds() : orgs.require(CurrentUser.get().orgId()).today();
        c.probationExtendedTo = base.plusMonths(r.months());
        employees.transition(e.getId(), EmployeeStatus.PROBATION, null, null, "Probation extended: " + r.reason());
        inbox.completeTasks("contract", c.getId());
        audit.record("probation.extend", "contract", c.getId(), "to " + c.probationExtendedTo);
        long total = ChronoUnit.MONTHS.between(c.startDate, c.probationExtendedTo);
        List<String> warnings = total > MAX_PROBATION_MONTHS
                ? List.of("Probation now totals " + total + " months, above the " + MAX_PROBATION_MONTHS + "-month guideline") : List.of();
        return response(c, warnings);
    }

    /**
     * Records an exit: final leave and suggested payout (PE-10), puts an active person on notice and starts
     * offboarding once (PE-08). Setting EXITED itself is a status change on or after the last day.
     */
    @Transactional
    ExitResponse exit(UUID employeeId, ExitRequest r) {
        CurrentUser u = CurrentUser.get();
        if (u.isSelf(employeeId)) throw ApiException.selfAction();
        Employee e = employees.require(employeeId);
        if (exits.findByEmployeeId(employeeId).isPresent()) throw ApiException.conflict("DUPLICATE", "An exit is already recorded");
        Organization org = orgs.require(u.orgId());
        BigDecimal days = leave.annualAvailable(employeeId);
        BigDecimal payout = contracts.findCurrent(employeeId).map(Contract::getBasicPay)
                .map(pay -> days.max(BigDecimal.ZERO).multiply(pay).divide(BigDecimal.valueOf(org.getPayoutDivisor()), 2, RoundingMode.HALF_UP))
                .orElse(null);
        ExitRecord x = new ExitRecord();
        x.employeeId = employeeId;
        x.exitType = r.exitType();
        x.reason = r.reason();
        x.lastWorkingDay = r.lastWorkingDay();
        x.rehireEligible = r.rehireEligible();
        x.finalLeaveDays = days;
        x.suggestedPayout = payout;
        x.notes = r.notes();
        x.createdBy = u.userId();
        exits.save(x);
        if (e.getStatus() == EmployeeStatus.ACTIVE) {
            employees.transition(employeeId, EmployeeStatus.ON_NOTICE, null, r.lastWorkingDay(), r.exitType() + ": " + (r.reason() == null ? "" : r.reason()));
        }
        checklists.startDefaultIfNone(employeeId, "OFFBOARDING", r.lastWorkingDay());
        audit.record("employee.exit", "employee", employeeId, r.exitType());
        return exitResponse(x, u);
    }

    @Transactional(readOnly = true)
    ExitResponse getExit(UUID employeeId) {
        employees.require(employeeId);
        return exits.findByEmployeeId(employeeId).map(x -> exitResponse(x, CurrentUser.get()))
                .orElseThrow(() -> ApiException.notFound("Exit record"));
    }

    /** Daily: tasks for managers 14 days before probation ends, reminders at 7 and 1 (spec 12.1). */
    @Transactional
    public void probationReminders() {
        LocalDate today = orgs.require(CurrentUser.get().orgId()).today();
        for (Contract c : contracts.findByCurrentTrue()) {
            LocalDate end = c.probationEnds();
            if (end == null) continue;
            long left = ChronoUnit.DAYS.between(today, end);
            if (left != 14 && left != 7 && left != 1) continue;
            Employee e = employees.require(c.employeeId);
            if (e.getStatus() != EmployeeStatus.PROBATION) continue;
            if (left == 14 && !inbox.hasOpenTask("contract", c.getId())) {
                NewTask t = e.getManagerId() != null
                        ? NewTask.forPerson(e.getManagerId(), TaskType.PROBATION, "Probation review: " + e.displayName(), "/people/" + e.getId(), "contract", c.getId(), e.getId())
                        : NewTask.forRole("HR", TaskType.PROBATION, "Probation review: " + e.displayName(), "/people/" + e.getId(), "contract", c.getId(), e.getId());
                inbox.task(t.due(end).detail("Confirm, extend or end probation, with a comment."));
            }
            if (e.getManagerId() != null) {
                inbox.notify(e.getManagerId(), Event.GENERAL, "Probation for " + e.displayName() + " ends in " + left + " days", null, "/people/" + e.getId());
            }
        }
    }

    // ---------- Internals ----------

    private ExitResponse exitResponse(ExitRecord x, CurrentUser u) {
        boolean money = u.isHr() || u.has(Role.FINANCE);
        return new ExitResponse(x.employeeId, x.exitType, x.reason, x.lastWorkingDay, x.rehireEligible, x.finalLeaveDays,
                money ? x.suggestedPayout : null, x.notes, x.createdAt);
    }

    private ContractResponse response(Contract c, List<String> warnings) {
        CurrentUser u = CurrentUser.get();
        boolean pay = u.isHr() || u.has(Role.FINANCE) || u.isSelf(c.employeeId);
        return new ContractResponse(c.getId(), c.employeeId, c.type, c.startDate, c.endDate, c.probationMonths,
                c.probationEndDate, c.probationExtendedTo, c.noticeDays, pay ? c.basicPay : null, c.currency,
                c.payFrequency, c.documentId, c.current, warnings.isEmpty() ? null : new ArrayList<>(warnings));
    }

    private Contract contract(UUID id) {
        return contracts.findInOrg(id).orElseThrow(() -> ApiException.notFound("Contract"));
    }

    private static void validateDates(Contract.Type type, LocalDate start, LocalDate end) {
        if (type.needsEndDate() && end == null) throw ApiException.badRequest("A " + type + " contract needs an end date");
        if (end != null && !end.isAfter(start)) throw ApiException.badRequest("The end date must be after the start date");
    }
}
