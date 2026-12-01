package com.ndai.staff.discipline;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ndai.staff.audit.AuditService;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.Json;
import com.ndai.staff.common.Pdf;
import com.ndai.staff.common.TenantEntity;
import com.ndai.staff.documents.DocumentService;
import com.ndai.staff.documents.EmployeeDocument;
import com.ndai.staff.employee.Employee;
import com.ndai.staff.employee.EmployeeRepository;
import com.ndai.staff.employee.EmployeeService;
import com.ndai.staff.inbox.Event;
import com.ndai.staff.inbox.InboxService;
import com.ndai.staff.org.Organization;
import com.ndai.staff.org.OrganizationRepository;
import com.ndai.staff.security.CurrentUser;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Performance improvement plans and warnings (spec 7.8, 8.2). Nothing in draft ever reaches the employee (PW-05). */
@Service
public class DisciplineService {

    // ---------- Records ----------
    @Entity(name = "Pip")
    @Table(name = "pips")
    static class Pip extends TenantEntity {
        @Column(name = "employee_id", nullable = false)
        UUID employeeId;
        @Column(name = "review_id")
        UUID reviewId;
        @Column(name = "owner_id")
        UUID ownerId;
        @Column(name = "start_date")
        LocalDate startDate;
        @Column(name = "end_date")
        LocalDate endDate;
        @Column(nullable = false)
        String goals = "[]";
        /** DRAFT, ACTIVE, EXTENDED, PASSED, FAILED */
        @Column(nullable = false)
        String status = "DRAFT";
        @Column(name = "outcome_note")
        String outcomeNote;
        @Column(name = "created_by")
        UUID createdBy;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
        @Version
        int version;
    }

    @Entity(name = "PipCheckin")
    @Table(name = "pip_checkins")
    static class Checkin extends TenantEntity {
        @Column(name = "pip_id", nullable = false)
        UUID pipId;
        @Column(nullable = false)
        LocalDate date;
        String notes;
        @Column(nullable = false)
        String progress = "[]";
        @Column(name = "by_id", nullable = false)
        UUID byId;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    @Entity(name = "Warning")
    @Table(name = "warnings")
    static class Warning extends TenantEntity {
        @Column(name = "employee_id", nullable = false)
        UUID employeeId;
        @Column(nullable = false)
        String type;
        @Column(name = "reason_category", nullable = false)
        String reasonCategory;
        @Column(nullable = false)
        String description;
        @Column(name = "review_id")
        UUID reviewId;
        @Column(name = "issued_by")
        UUID issuedBy;
        @Column(name = "issued_at")
        Instant issuedAt;
        @Column(name = "expires_at")
        LocalDate expiresAt;
        /** DRAFT, ISSUED, ACKNOWLEDGED, WITHDRAWN, EXPIRED */
        @Column(nullable = false)
        String status = "DRAFT";
        @Column(name = "letter_document_id")
        UUID letterDocumentId;
        @Column(name = "employee_response")
        String employeeResponse;
        @Column(name = "acknowledged_at")
        Instant acknowledgedAt;
        @Column(name = "withdrawn_reason")
        String withdrawnReason;
        @Column(name = "created_by")
        UUID createdBy;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
        @Version
        int version;
    }

    interface PipRepo extends JpaRepository<Pip, UUID> {
        @Query("select p from Pip p where p.id = :id")
        Optional<Pip> findInOrg(UUID id);

        List<Pip> findAllByOrderByCreatedAtDesc();

        List<Pip> findByEmployeeIdInOrderByCreatedAtDesc(Collection<UUID> ids);

        List<Pip> findByStatusIn(Collection<String> statuses);
    }

    interface CheckinRepo extends JpaRepository<Checkin, UUID> {
        List<Checkin> findByPipIdOrderByDate(UUID pipId);
    }

    interface WarningRepo extends JpaRepository<Warning, UUID> {
        @Query("select w from Warning w where w.id = :id")
        Optional<Warning> findInOrg(UUID id);

        List<Warning> findAllByOrderByCreatedAtDesc();

        List<Warning> findByEmployeeIdInOrderByCreatedAtDesc(Collection<UUID> ids);

        List<Warning> findByStatusIn(Collection<String> statuses);
    }

    // ---------- DTOs ----------
    record Goal(@NotBlank @Size(max = 500) String goal, @Size(max = 500) String measure, @Size(max = 200) String target) {
    }

    record PipRequest(@NotNull UUID employeeId, UUID ownerId, @NotNull List<@Valid Goal> goals) {
    }

    record PipPatch(UUID ownerId, List<@Valid Goal> goals) {
    }

    record StartPip(LocalDate startDate) {
    }

    record Progress(@Min(0) int goalIndex, @Min(0) @Max(100) int pct) {
    }

    record CheckinRequest(LocalDate date, @Size(max = 2000) String notes, @NotNull List<@Valid Progress> progress) {
    }

    record ExtendPip(@Min(1) @Max(90) int days, @NotBlank @Size(min = 3, max = 500) String reason) {
    }

    record ClosePip(@NotNull @Pattern(regexp = "PASSED|FAILED") String outcome, @Size(max = 2000) String note) {
    }

    record CheckinResponse(UUID id, LocalDate date, String notes, List<Progress> progress, UUID byId, Instant createdAt) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record PipResponse(UUID id, UUID employeeId, String employeeName, UUID reviewId, UUID ownerId, LocalDate startDate,
                       LocalDate endDate, List<Goal> goals, String status, String outcomeNote, List<CheckinResponse> checkins,
                       List<String> nextSteps, Instant createdAt) {
    }

    record WarningRequest(@NotNull UUID employeeId,
                          @NotNull @Pattern(regexp = "VERBAL|FIRST_WRITTEN|FINAL_WRITTEN|SUSPENSION|SHOW_CAUSE") String type,
                          @NotNull @Pattern(regexp = "ATTENDANCE|CONDUCT|PERFORMANCE|POLICY_BREACH") String reasonCategory,
                          @NotBlank @Size(max = 4000) String description) {
    }

    record WarningPatch(@Pattern(regexp = "VERBAL|FIRST_WRITTEN|FINAL_WRITTEN|SUSPENSION|SHOW_CAUSE") String type,
                        @Pattern(regexp = "ATTENDANCE|CONDUCT|PERFORMANCE|POLICY_BREACH") String reasonCategory,
                        @Size(max = 4000) String description) {
    }

    record Acknowledge(@Size(max = 2000) String response) {
    }

    record Withdraw(@NotBlank @Size(min = 3, max = 500) String reason) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record WarningResponse(UUID id, UUID employeeId, String employeeName, String type, String reasonCategory,
                           String description, UUID reviewId, String status, Instant issuedAt, LocalDate expiresAt,
                           UUID letterDocumentId, String employeeResponse, Instant acknowledgedAt, String withdrawnReason,
                           Instant createdAt) {
    }

    private static final Set<String> RUNNING = Set.of("ACTIVE", "EXTENDED");

    private final PipRepo pips;
    private final CheckinRepo checkins;
    private final WarningRepo warnings;
    private final EmployeeService employeeService;
    private final EmployeeRepository employees;
    private final DocumentService documents;
    private final InboxService inbox;
    private final OrganizationRepository orgs;
    private final AuditService audit;

    DisciplineService(PipRepo pips, CheckinRepo checkins, WarningRepo warnings, EmployeeService employeeService,
                      EmployeeRepository employees, DocumentService documents, InboxService inbox,
                      OrganizationRepository orgs, AuditService audit) {
        this.pips = pips;
        this.checkins = checkins;
        this.warnings = warnings;
        this.employeeService = employeeService;
        this.employees = employees;
        this.documents = documents;
        this.inbox = inbox;
        this.orgs = orgs;
        this.audit = audit;
    }

    // ---------- For reviews (band and flag actions) ----------

    public UUID pipDraft(UUID employeeId, UUID reviewId, UUID ownerId, String goal) {
        Pip p = new Pip();
        p.employeeId = employeeId;
        p.reviewId = reviewId;
        p.ownerId = ownerId;
        p.goals = Json.write(List.of(new Goal(goal, "Weekly check-ins", "Back to Meets expectations")));
        p.createdBy = userId();
        pips.save(p);
        audit.record("pip.draft", "pip", p.getId(), "from review");
        return p.getId();
    }

    public UUID warningDraft(UUID employeeId, UUID reviewId, String reasonCategory, String description) {
        Warning w = new Warning();
        w.employeeId = employeeId;
        w.reviewId = reviewId;
        w.type = "FIRST_WRITTEN";
        w.reasonCategory = reasonCategory;
        w.description = description;
        w.createdBy = userId();
        warnings.save(w);
        audit.record("warning.draft", "warning", w.getId(), "from review");
        return w.getId();
    }

    /** Active (issued, not expired or withdrawn) warnings for a person, for the HR view. */
    public long activeWarnings(UUID employeeId) {
        return warnings.findByEmployeeIdInOrderByCreatedAtDesc(List.of(employeeId)).stream()
                .filter(w -> w.status.equals("ISSUED") || w.status.equals("ACKNOWLEDGED")).count();
    }

    // ---------- PIPs ----------

    @Transactional(readOnly = true)
    List<PipResponse> listPips(UUID employeeId, String status) {
        CurrentUser u = CurrentUser.get();
        List<Pip> list = u.isHr() && employeeId == null ? pips.findAllByOrderByCreatedAtDesc()
                : pips.findByEmployeeIdInOrderByCreatedAtDesc(scope(employeeId));
        return list.stream().filter(p -> canSeePip(p, u)).filter(p -> status == null || p.status.equals(status))
                .map(p -> pip(p, false, null)).toList();
    }

    @Transactional(readOnly = true)
    PipResponse getPip(UUID id) {
        Pip p = visiblePip(id);
        return pip(p, true, null);
    }

    /** HR, or a manager proposing for a direct report (never about yourself). */
    @Transactional
    PipResponse createPip(PipRequest r) {
        CurrentUser u = CurrentUser.get();
        Employee e = employeeService.require(r.employeeId());
        if (u.isSelf(e.getId())) throw ApiException.selfAction();
        if (!u.isHr() && !EmployeeService.isDirectReport(e, u)) throw ApiException.notFound("Employee");
        Pip p = new Pip();
        p.employeeId = e.getId();
        p.ownerId = r.ownerId() != null ? employeeService.require(r.ownerId()).getId() : e.getManagerId();
        p.goals = Json.write(r.goals());
        p.createdBy = u.userId();
        pips.save(p);
        audit.record("pip.create", "pip", p.getId(), null);
        return pip(p, true, null);
    }

    @Transactional
    PipResponse patchPip(UUID id, PipPatch r) {
        Pip p = ownedPip(id);
        if (!"DRAFT".equals(p.status)) throw ApiException.conflict("INVALID_TRANSITION", "Only a draft plan can be edited");
        if (r.ownerId() != null) p.ownerId = employeeService.require(r.ownerId()).getId();
        if (r.goals() != null) p.goals = Json.write(r.goals());
        return pip(p, true, null);
    }

    /** PW-01: at least one goal; runs 30 days. */
    @Transactional
    PipResponse startPip(UUID id, LocalDate startDate) {
        Pip p = ownedPip(id);
        if (!"DRAFT".equals(p.status)) throw ApiException.conflict("INVALID_TRANSITION", "This plan has already started");
        if (goals(p).isEmpty()) throw ApiException.unprocessable("VALIDATION_FAILED", "Add at least one goal first");
        p.startDate = startDate != null ? startDate : orgs.require(CurrentUser.get().orgId()).today();
        p.endDate = p.startDate.plusDays(30);
        p.status = "ACTIVE";
        notifyPip(p, "An improvement plan has started");
        audit.record("pip.start", "pip", p.getId(), null);
        return pip(p, true, null);
    }

    /** PW-02: progress per goal 0-100 and a note; visible to both; never edited afterwards. */
    @Transactional
    PipResponse checkin(UUID id, CheckinRequest r) {
        Pip p = ownedPip(id);
        if (!RUNNING.contains(p.status)) throw ApiException.conflict("INVALID_TRANSITION", "Check-ins are for a running plan");
        int goalCount = goals(p).size();
        if (r.progress().stream().anyMatch(x -> x.goalIndex() >= goalCount)) throw ApiException.badRequest("Unknown goal index");
        Checkin c = new Checkin();
        c.pipId = p.getId();
        c.date = r.date() != null ? r.date() : orgs.require(CurrentUser.get().orgId()).today();
        c.notes = r.notes();
        c.progress = Json.write(r.progress());
        c.byId = CurrentUser.get().requireEmployeeId();
        checkins.save(c);
        return pip(p, true, null);
    }

    @Transactional
    PipResponse extendPip(UUID id, ExtendPip r) {
        Pip p = ownedPip(id);
        if (!RUNNING.contains(p.status)) throw ApiException.conflict("INVALID_TRANSITION", "Only a running plan can be extended");
        p.endDate = p.endDate.plusDays(r.days());
        p.status = "EXTENDED";
        audit.record("pip.extend", "pip", p.getId(), r.reason());
        return pip(p, true, null);
    }

    /** PW-03: failing never issues anything by itself; the response offers next steps. */
    @Transactional
    PipResponse closePip(UUID id, ClosePip r) {
        Pip p = ownedPip(id);
        if (!RUNNING.contains(p.status)) throw ApiException.conflict("INVALID_TRANSITION", "Only a running plan can be closed");
        p.status = r.outcome();
        p.outcomeNote = r.note();
        notifyPip(p, "Your improvement plan has been closed");
        audit.record("pip.close", "pip", p.getId(), r.outcome());
        return pip(p, true, "FAILED".equals(r.outcome()) ? List.of("ISSUE_WARNING", "EXIT") : null);
    }

    // ---------- Warnings ----------

    @Transactional(readOnly = true)
    List<WarningResponse> listWarnings(UUID employeeId, String status) {
        CurrentUser u = CurrentUser.get();
        List<Warning> list = u.isHr() && employeeId == null ? warnings.findAllByOrderByCreatedAtDesc()
                : warnings.findByEmployeeIdInOrderByCreatedAtDesc(scope(employeeId));
        return responses(list.stream().filter(w -> canSeeWarning(w, u)).filter(w -> status == null || w.status.equals(status)).toList());
    }

    @Transactional(readOnly = true)
    WarningResponse getWarning(UUID id) {
        return responses(List.of(visibleWarning(id))).getFirst();
    }

    @Transactional
    WarningResponse createWarning(WarningRequest r) {
        CurrentUser u = CurrentUser.get();
        Employee e = employeeService.require(r.employeeId());
        if (u.isSelf(e.getId())) throw ApiException.selfAction();
        if (!u.isHr() && !EmployeeService.isDirectReport(e, u)) throw ApiException.notFound("Employee");
        Warning w = new Warning();
        w.employeeId = e.getId();
        w.type = r.type();
        w.reasonCategory = r.reasonCategory();
        w.description = r.description().trim();
        w.createdBy = u.userId();
        warnings.save(w);
        audit.record("warning.create", "warning", w.getId(), w.type);
        return responses(List.of(w)).getFirst();
    }

    @Transactional
    WarningResponse patchWarning(UUID id, WarningPatch r) {
        CurrentUser u = CurrentUser.get();
        Warning w = visibleWarning(id);
        if (!"DRAFT".equals(w.status)) throw ApiException.conflict("INVALID_TRANSITION", "Issued warnings can't be edited; withdraw instead"); // PW-08
        if (!u.isHr() && !u.userId().equals(w.createdBy)) throw ApiException.forbidden();
        if (r.type() != null) w.type = r.type();
        if (r.reasonCategory() != null) w.reasonCategory = r.reasonCategory();
        if (r.description() != null) w.description = r.description().trim();
        return responses(List.of(w)).getFirst();
    }

    /** PW-06: date, 12-month expiry, letter PDF in documents, notification. HR or Org Admin, never about themselves. */
    @Transactional
    WarningResponse issue(UUID id) {
        CurrentUser u = CurrentUser.get();
        Warning w = TenantEntity.owned(warnings.findById(id), "Warning");
        if (u.isSelf(w.employeeId)) throw ApiException.selfAction();
        if (!"DRAFT".equals(w.status)) throw ApiException.conflict("INVALID_TRANSITION", "Only a draft can be issued");
        Employee e = employeeService.require(w.employeeId);
        Organization org = orgs.require(u.orgId());
        LocalDate today = org.today();
        w.status = "ISSUED";
        w.issuedBy = u.userId();
        w.issuedAt = Instant.now();
        w.expiresAt = today.plusMonths(12);
        DateTimeFormatter f = DateTimeFormatter.ofPattern("d MMMM yyyy");
        byte[] letter = Pdf.letter(org.getName(), label(w.type), List.of(
                today.format(f), "Dear " + e.getFirstName() + ",",
                "This letter records a " + label(w.type).toLowerCase() + " about " + w.reasonCategory.toLowerCase().replace('_', ' ') + ".",
                w.description,
                "This warning stays on your record until " + w.expiresAt.format(f) + ".",
                "Please acknowledge receipt in the staff portal. Acknowledging confirms you received this letter, not that you agree with it. You may add a response.",
                org.getName()));
        w.letterDocumentId = documents.attachGenerated(e.getId(), EmployeeDocument.Category.WARNING_LETTER, label(w.type),
                letter, false, true).getId();
        inbox.notify(e.getId(), Event.WARNING_ISSUED, "A letter has been added to your record", null, "/me/warnings/" + w.getId());
        audit.record("warning.issue", "warning", w.getId(), w.type);
        return responses(List.of(w)).getFirst();
    }

    /** PW-08: a mistake is withdrawn with a reason and stays on record. */
    @Transactional
    WarningResponse withdraw(UUID id, String reason) {
        Warning w = TenantEntity.owned(warnings.findById(id), "Warning");
        if (CurrentUser.get().isSelf(w.employeeId)) throw ApiException.selfAction();
        if ("WITHDRAWN".equals(w.status)) throw ApiException.conflict("INVALID_TRANSITION", "Already withdrawn");
        w.status = "WITHDRAWN";
        w.withdrawnReason = reason.trim();
        audit.record("warning.withdraw", "warning", w.getId(), reason);
        return responses(List.of(w)).getFirst();
    }

    /** PW-07: receipt, not agreement. */
    @Transactional
    WarningResponse acknowledge(UUID id, String response) {
        CurrentUser u = CurrentUser.get();
        Warning w = visibleWarning(id);
        if (!u.isSelf(w.employeeId)) throw ApiException.notFound("Warning");
        if (!"ISSUED".equals(w.status)) throw ApiException.conflict("INVALID_TRANSITION", "Nothing to acknowledge");
        w.status = "ACKNOWLEDGED";
        w.acknowledgedAt = Instant.now();
        w.employeeResponse = response;
        audit.record("warning.acknowledge", "warning", w.getId(), null);
        return responses(List.of(w)).getFirst();
    }

    @Transactional
    ResponseEntity<byte[]> letter(UUID id) {
        Warning w = visibleWarning(id);
        if (w.letterDocumentId == null) throw ApiException.notFound("Letter");
        return documents.download(w.letterDocumentId);
    }

    /** Daily: issued warnings past their expiry become EXPIRED. */
    @Transactional
    public int expireWarnings() {
        LocalDate today = orgs.require(CurrentUser.get().orgId()).today();
        int n = 0;
        for (Warning w : warnings.findByStatusIn(List.of("ISSUED", "ACKNOWLEDGED"))) {
            if (w.expiresAt != null && w.expiresAt.isBefore(today)) {
                w.status = "EXPIRED";
                n++;
            }
        }
        return n;
    }

    /** Daily: remind PIP owners on check-in days (weekly from the start) and at the end. */
    @Transactional
    public void pipReminders() {
        LocalDate today = orgs.require(CurrentUser.get().orgId()).today();
        for (Pip p : pips.findByStatusIn(RUNNING)) {
            if (p.ownerId == null || p.startDate == null) continue;
            long days = java.time.temporal.ChronoUnit.DAYS.between(p.startDate, today);
            if ((days > 0 && days % 7 == 0) || today.equals(p.endDate)) {
                inbox.notify(p.ownerId, Event.PIP, today.equals(p.endDate) ? "An improvement plan ends today" : "Improvement plan check-in due",
                        null, "/pips/" + p.getId());
            }
        }
    }

    // ---------- Internals ----------

    private Collection<UUID> scope(UUID employeeId) {
        if (employeeId != null) return List.of(employeeService.requireInScope(employeeId, false).getId());
        return employeeService.visibleEmployees(false).stream().map(Employee::getId).toList();
    }

    /** HR all; owner and the subject's manager everything; the subject only once it has started. */
    private static boolean canSeePip(Pip p, CurrentUser u) {
        if (u.isHr() || u.isSelf(p.ownerId)) return true;
        if (u.isSelf(p.employeeId)) return !"DRAFT".equals(p.status);
        return true; // reached only for employees in the caller's scope (their reports)
    }

    private static boolean canSeeWarning(Warning w, CurrentUser u) {
        if (u.isHr()) return true;
        if (u.isSelf(w.employeeId)) return !"DRAFT".equals(w.status);
        return true; // a manager, for their reports
    }

    private Pip visiblePip(UUID id) {
        CurrentUser u = CurrentUser.get();
        Pip p = pips.findInOrg(id).orElseThrow(() -> ApiException.notFound("Plan"));
        Employee e = employeeService.require(p.employeeId);
        boolean inScope = u.isHr() || u.isSelf(e.getId()) || EmployeeService.isDirectReport(e, u) || u.isSelf(p.ownerId);
        if (!inScope || !canSeePip(p, u)) throw ApiException.notFound("Plan");
        return p;
    }

    /** Owner, HR or Org Admin may change a plan; never the person it is about. */
    private Pip ownedPip(UUID id) {
        CurrentUser u = CurrentUser.get();
        Pip p = visiblePip(id);
        if (u.isSelf(p.employeeId)) throw ApiException.selfAction();
        if (!u.isHr() && !u.isSelf(p.ownerId)) throw ApiException.forbidden();
        return p;
    }

    private Warning visibleWarning(UUID id) {
        CurrentUser u = CurrentUser.get();
        Warning w = warnings.findInOrg(id).orElseThrow(() -> ApiException.notFound("Warning"));
        Employee e = employeeService.require(w.employeeId);
        boolean inScope = u.isHr() || u.isSelf(e.getId()) || EmployeeService.isDirectReport(e, u);
        if (!inScope || !canSeeWarning(w, u)) throw ApiException.notFound("Warning");
        return w;
    }

    private void notifyPip(Pip p, String title) {
        List<UUID> people = new ArrayList<>(List.of(p.employeeId));
        if (p.ownerId != null) people.add(p.ownerId);
        inbox.notify(people, Event.PIP, title, null, "/pips/" + p.getId());
    }

    private static List<Goal> goals(Pip p) {
        return Json.read(p.goals, new TypeReference<List<Goal>>() {
        });
    }

    private PipResponse pip(Pip p, boolean withCheckins, List<String> nextSteps) {
        Employee e = employees.findInOrg(p.employeeId).orElse(null);
        List<CheckinResponse> cs = withCheckins ? checkins.findByPipIdOrderByDate(p.getId()).stream()
                .map(c -> new CheckinResponse(c.getId(), c.date, c.notes, Json.read(c.progress, new TypeReference<List<Progress>>() {
                }), c.byId, c.createdAt)).toList() : null;
        return new PipResponse(p.getId(), p.employeeId, e == null ? null : e.displayName(), p.reviewId, p.ownerId, p.startDate,
                p.endDate, goals(p), p.status, p.outcomeNote, cs, nextSteps, p.createdAt);
    }

    private List<WarningResponse> responses(List<Warning> list) {
        Map<UUID, Employee> people = list.isEmpty() ? Map.of() : employees.findByIdIn(list.stream().map(w -> w.employeeId)
                .collect(Collectors.toSet())).stream().collect(Collectors.toMap(Employee::getId, Function.identity()));
        return list.stream().map(w -> {
            Employee e = people.get(w.employeeId);
            return new WarningResponse(w.getId(), w.employeeId, e == null ? null : e.displayName(), w.type, w.reasonCategory,
                    w.description, w.reviewId, w.status, w.issuedAt, w.expiresAt, w.letterDocumentId, w.employeeResponse,
                    w.acknowledgedAt, w.withdrawnReason, w.createdAt);
        }).toList();
    }

    private static String label(String type) {
        return switch (type) {
            case "VERBAL" -> "Verbal warning (record)";
            case "FIRST_WRITTEN" -> "First written warning";
            case "FINAL_WRITTEN" -> "Final written warning";
            case "SUSPENSION" -> "Suspension";
            default -> "Show-cause letter";
        };
    }

    private static UUID userId() {
        try {
            return CurrentUser.get().userId();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
