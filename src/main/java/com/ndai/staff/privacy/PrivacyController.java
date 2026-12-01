package com.ndai.staff.privacy;

import com.ndai.staff.audit.AuditService;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.TenantEntity;
import com.ndai.staff.employee.Employee;
import com.ndai.staff.employee.EmployeeService;
import com.ndai.staff.employee.EmployeeStatus;
import com.ndai.staff.org.Organization;
import com.ndai.staff.org.OrganizationRepository;
import com.ndai.staff.profile.ProfileRecords.StatutoryRepository;
import com.ndai.staff.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Data subject rights and incident records (spec 13.2, section 17). */
@Tag(name = "privacy")
@RestController
@RequestMapping("/api/v1")
class PrivacyController {

    @Entity(name = "Breach")
    @Table(name = "breaches")
    static class Breach extends TenantEntity {
        @Column(name = "occurred_on", nullable = false)
        LocalDate occurredOn;
        @Column(name = "discovered_on", nullable = false)
        LocalDate discoveredOn;
        @Column(nullable = false)
        String scope;
        String actions;
        @Column(name = "notified_odpc", nullable = false)
        boolean notifiedOdpc;
        @Column(name = "notified_subjects", nullable = false)
        boolean notifiedSubjects;
        /** OPEN, CONTAINED, CLOSED */
        @Column(nullable = false)
        String status = "OPEN";
        @Column(name = "created_by")
        UUID createdBy;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    interface BreachRepo extends JpaRepository<Breach, UUID> {
        List<Breach> findAllByOrderByOccurredOnDesc();
    }

    record BreachInput(@NotNull LocalDate occurredOn, @NotNull LocalDate discoveredOn, @NotBlank @Size(max = 4000) String scope,
                       @Size(max = 4000) String actions, boolean notifiedOdpc, boolean notifiedSubjects,
                       @Pattern(regexp = "OPEN|CONTAINED|CLOSED") String status) {
    }

    record BreachResponse(UUID id, LocalDate occurredOn, LocalDate discoveredOn, String scope, String actions, boolean notifiedOdpc,
                          boolean notifiedSubjects, String status, Instant createdAt) {
    }

    record AnonymizeInput(@NotBlank @Size(min = 5, max = 500) String reason,
                          /** Type the employee number to confirm. This can't be undone. */ @NotBlank String confirm) {
    }

    record SensitiveView(UUID actorId, String action, String field, Instant at) {
    }

    private final BreachRepo breaches;
    private final EmployeeService employees;
    private final StatutoryRepository statutory;
    private final OrganizationRepository orgs;
    private final AuditService audit;
    private final JdbcTemplate jdbc;

    PrivacyController(BreachRepo breaches, EmployeeService employees, StatutoryRepository statutory, OrganizationRepository orgs,
                      AuditService audit, JdbcTemplate jdbc) {
        this.breaches = breaches;
        this.employees = employees;
        this.statutory = statutory;
        this.orgs = orgs;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    /**
     * PR-07: my own data. Leaves out drafts, confidential documents and other people's details; statutory ids are
     * masked here (reveal them one at a time). Audited.
     */
    // ponytail: built and returned in the request (one person's data is small); the spec's zip-by-job can wrap this later.
    @Operation(summary = "Download my data (JSON)")
    @GetMapping("/me/export")
    @Transactional(readOnly = true)
    ResponseEntity<Map<String, Object>> export() {
        CurrentUser u = CurrentUser.get();
        UUID me = u.requireEmployeeId(), org = u.orgId();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("exportedAt", Instant.now());
        out.put("profile", one("""
                select employee_number, first_name, middle_name, last_name, preferred_name, work_email, personal_email, phone, gender,
                       date_of_birth, nationality, address, county, status, start_date, last_working_day, bio, skills, linkedin
                from employees where organization_id = ? and id = ?""", org, me));
        out.put("emergencyContacts", jdbc.queryForList("select name, relationship, phone, alt_phone, is_primary from emergency_contacts where organization_id = ? and employee_id = ?", org, me));
        out.put("nextOfKin", jdbc.queryForList("select name, relationship, phone, share_pct from next_of_kin where organization_id = ? and employee_id = ?", org, me));
        out.put("statusHistory", jdbc.queryForList("select from_status, to_status, effective_date, reason from employment_status_history where organization_id = ? and employee_id = ? order by created_at", org, me));
        out.put("contracts", jdbc.queryForList("select type, start_date, end_date, probation_end_date, notice_days, basic_pay, currency from contracts where organization_id = ? and employee_id = ? order by start_date", org, me));
        out.put("leaveRequests", jdbc.queryForList("select r.start_date, r.end_date, r.days, r.status, r.reason, t.name as leave_type from leave_requests r join leave_types t on t.id = r.leave_type_id where r.organization_id = ? and r.employee_id = ? order by r.start_date", org, me));
        out.put("leaveLedger", jdbc.queryForList("select l.entry_type, l.days, l.period, l.reason, t.code from leave_ledger l join leave_types t on t.id = l.leave_type_id where l.organization_id = ? and l.employee_id = ? order by l.created_at", org, me));
        out.put("clockEvents", jdbc.queryForList("select ts, direction, source from attendance_punches where organization_id = ? and employee_id = ? order by ts", org, me));
        out.put("absenceNotices", jdbc.queryForList("select date, reason, note, submitted_at from absence_notices where organization_id = ? and employee_id = ? order by date", org, me));
        out.put("reviews", jdbc.queryForList("select c.name as cycle, r.status, r.final_score, r.rating, r.manager_comments, r.employee_comments from reviews r join review_cycles c on c.id = r.cycle_id where r.organization_id = ? and r.employee_id = ? and r.status in ('SHARED','ACKNOWLEDGED','DISPUTED','SIGNED','CLOSED')", org, me));
        out.put("warnings", jdbc.queryForList("select type, reason_category, description, status, issued_at, expires_at, employee_response from warnings where organization_id = ? and employee_id = ? and status <> 'DRAFT'", org, me));
        out.put("improvementPlans", jdbc.queryForList("select start_date, end_date, goals, status, outcome_note from pips where organization_id = ? and employee_id = ? and status <> 'DRAFT'", org, me));
        out.put("policyAcknowledgements", jdbc.queryForList("select p.title, a.version, a.acknowledged_at from policy_acknowledgements a join policies p on p.id = a.policy_id where a.organization_id = ? and a.employee_id = ?", org, me));
        out.put("documents", jdbc.queryForList("select category, title, version, issue_date, expiry_date, created_at from employee_documents where organization_id = ? and employee_id = ? and deleted_at is null and not confidential and visible_to_employee", org, me));
        out.put("statutory", statutory.findByEmployee(me).map(s -> "Held on file; reveal values one at a time in the app").orElse(null));
        audit.record("privacy.export", "employee", me, null);
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"my-data.json\"").body(out);
    }

    @Operation(summary = "Who has looked at my sensitive details (reveals of my statutory ids and payout details)")
    @GetMapping("/me/sensitive-views")
    @Transactional(readOnly = true)
    List<SensitiveView> sensitiveViews() {
        CurrentUser u = CurrentUser.get();
        return jdbc.query("select actor_id, action, detail, created_at from audit_logs where organization_id = ? and resource_type = 'employee' "
                        + "and resource_id = ? and action in ('statutory.reveal', 'document.download') order by created_at desc limit 200",
                (rs, i) -> new SensitiveView((UUID) rs.getObject(1), rs.getString(2), rs.getString(3), rs.getTimestamp(4).toInstant()),
                u.orgId(), u.requireEmployeeId());
    }

    /**
     * PR-08: only for exited people past the retention period, with a reason and the employee number typed to confirm.
     * Clears identity, contact, statutory, payout, kin and documents; keeps dated facts reports need. Can't be undone.
     */
    @Operation(summary = "Anonymize an exited employee after the retention period (Org Admin). Can't be undone")
    @PostMapping("/employees/{id}/anonymize")
    @PreAuthorize("hasRole('ORG_ADMIN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void anonymize(@PathVariable UUID id, @Valid @RequestBody AnonymizeInput in) {
        CurrentUser u = CurrentUser.get();
        if (u.isSelf(id)) throw ApiException.selfAction();
        Employee e = employees.require(id);
        Organization org = orgs.require(u.orgId());
        if (e.getStatus() != EmployeeStatus.EXITED || e.getLastWorkingDay() == null) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only people who have exited can be anonymized");
        }
        LocalDate allowed = e.getLastWorkingDay().plusYears(org.getRetentionYears());
        if (org.today().isBefore(allowed)) {
            throw ApiException.conflict("INVALID_TRANSITION", "The retention period runs until " + allowed);
        }
        if (!in.confirm().trim().equalsIgnoreCase(e.getEmployeeNumber())) throw ApiException.badRequest("Type the employee number to confirm");
        e.anonymize();
        statutory.findByEmployee(id).ifPresent(s -> s.clear());
        jdbc.update("delete from emergency_contacts where organization_id = ? and employee_id = ?", org.getId(), id);
        jdbc.update("delete from next_of_kin where organization_id = ? and employee_id = ?", org.getId(), id);
        jdbc.update("update employee_documents set deleted_at = now() where organization_id = ? and employee_id = ? and deleted_at is null", org.getId(), id);
        // D-20: audit rows hold ids, never names, so the log is anonymized with the person.
        audit.record("privacy.anonymize", "employee", id, in.reason());
    }

    // ---------- Breach log ----------
    @GetMapping("/breaches")
    @PreAuthorize("hasRole('ORG_ADMIN')")
    @Transactional(readOnly = true)
    List<BreachResponse> breaches() {
        return breaches.findAllByOrderByOccurredOnDesc().stream().map(PrivacyController::breach).toList();
    }

    @PostMapping("/breaches")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ORG_ADMIN')")
    @Transactional
    BreachResponse createBreach(@Valid @RequestBody BreachInput in) {
        Breach b = new Breach();
        b.createdBy = CurrentUser.get().userId();
        apply(b, in);
        breaches.save(b);
        audit.record("breach.create", "breach", b.getId(), null);
        return breach(b);
    }

    @PatchMapping("/breaches/{id}")
    @PreAuthorize("hasRole('ORG_ADMIN')")
    @Transactional
    BreachResponse updateBreach(@PathVariable UUID id, @Valid @RequestBody BreachInput in) {
        Breach b = TenantEntity.owned(breaches.findById(id), "Breach");
        apply(b, in);
        audit.record("breach.update", "breach", b.getId(), b.status);
        return breach(b);
    }

    private static void apply(Breach b, BreachInput in) {
        b.occurredOn = in.occurredOn();
        b.discoveredOn = in.discoveredOn();
        b.scope = in.scope();
        b.actions = in.actions();
        b.notifiedOdpc = in.notifiedOdpc();
        b.notifiedSubjects = in.notifiedSubjects();
        if (in.status() != null) b.status = in.status();
    }

    private static BreachResponse breach(Breach b) {
        return new BreachResponse(b.getId(), b.occurredOn, b.discoveredOn, b.scope, b.actions, b.notifiedOdpc, b.notifiedSubjects,
                b.status, b.createdAt);
    }

    private Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> rows = jdbc.queryForList(sql, args);
        return rows.isEmpty() ? null : rows.getFirst();
    }
}
