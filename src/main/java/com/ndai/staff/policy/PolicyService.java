package com.ndai.staff.policy;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ndai.staff.audit.AuditService;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.TenantEntity;
import com.ndai.staff.employee.Employee;
import com.ndai.staff.employee.EmployeeEvents;
import com.ndai.staff.employee.EmployeeRepository;
import com.ndai.staff.employee.EmployeeService;
import com.ndai.staff.employee.EmployeeStatus;
import com.ndai.staff.inbox.Event;
import com.ndai.staff.inbox.InboxService;
import com.ndai.staff.inbox.InboxService.NewTask;
import com.ndai.staff.inbox.TaskType;
import com.ndai.staff.lifecycle.ChecklistService;
import com.ndai.staff.org.OrganizationRepository;
import com.ndai.staff.security.CurrentUser;
import com.ndai.staff.security.Role;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.hibernate.annotations.SQLRestriction;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** SOPs and HR policies with versions and acknowledgements (spec 8.1). */
@Service
public class PolicyService {

    @Entity(name = "Policy")
    @Table(name = "policies")
    @SQLRestriction("deleted_at is null")
    static class Policy extends TenantEntity {
        /** POLICY or SOP */
        @Column(nullable = false)
        String kind;
        @Column(nullable = false)
        String title;
        String category;
        /** Comma-separated; null means everyone. */
        @Column(name = "department_ids")
        String departmentIds;
        @Column(name = "owner_id")
        UUID ownerId;
        @Column(name = "requires_ack", nullable = false)
        boolean requiresAck;
        @Column(name = "ack_due")
        LocalDate ackDue;
        @Column(name = "review_by")
        LocalDate reviewBy;
        String tags;
        @Column(name = "deleted_at")
        Instant deletedAt;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();

        List<UUID> departments() {
            return departmentIds == null || departmentIds.isBlank() ? List.of()
                    : Arrays.stream(departmentIds.split(",")).map(UUID::fromString).toList();
        }

        boolean audience(Employee e) {
            return departments().isEmpty() || (e.getDepartmentId() != null && departments().contains(e.getDepartmentId()));
        }
    }

    @Entity(name = "PolicyVersion")
    @Table(name = "policy_versions")
    static class Version extends TenantEntity {
        @Column(name = "policy_id", nullable = false)
        UUID policyId;
        @Column(nullable = false)
        int version;
        @Column(nullable = false)
        String body;
        /** D-10: the UI's text format (# headings, - lists, **bold**). */
        @Column(nullable = false)
        String format = "text";
        @Column(name = "file_id")
        UUID fileId;
        @Column(name = "effective_date")
        LocalDate effectiveDate;
        @Column(name = "material_change", nullable = false)
        boolean materialChange = true;
        String note;
        @Column(name = "published_at")
        Instant publishedAt;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    @Entity(name = "PolicyAck")
    @Table(name = "policy_acknowledgements")
    static class Ack extends TenantEntity {
        @Column(name = "policy_id", nullable = false)
        UUID policyId;
        @Column(name = "policy_version_id", nullable = false)
        UUID policyVersionId;
        @Column(nullable = false)
        int version;
        @Column(name = "employee_id", nullable = false)
        UUID employeeId;
        String ip;
        @Column(name = "acknowledged_at", nullable = false)
        Instant acknowledgedAt = Instant.now();
    }

    interface PolicyRepo extends JpaRepository<Policy, UUID> {
        @Query("select p from Policy p where p.id = :id")
        Optional<Policy> findInOrg(UUID id);

        List<Policy> findAllByOrderByTitle();
    }

    interface VersionRepo extends JpaRepository<Version, UUID> {
        @Query("select v from PolicyVersion v where v.id = :id")
        Optional<Version> findInOrg(UUID id);

        List<Version> findByPolicyIdOrderByVersionDesc(UUID policyId);

        List<Version> findByPolicyIdInAndPublishedAtIsNotNull(Collection<UUID> policyIds);
    }

    interface AckRepo extends JpaRepository<Ack, UUID> {
        List<Ack> findByPolicyId(UUID policyId);

        List<Ack> findByEmployeeId(UUID employeeId);
    }

    // ---------- DTOs ----------
    record PolicyInput(@NotNull @Pattern(regexp = "POLICY|SOP") String kind, @NotBlank @Size(max = 200) String title,
                       @Size(max = 80) String category, List<UUID> departmentIds, UUID ownerId, LocalDate reviewBy,
                       @Size(max = 255) String tags, @Size(max = 200000) String body) {
    }

    record PolicyPatch(@Size(min = 1, max = 200) String title, @Size(max = 80) String category, List<UUID> departmentIds,
                       UUID ownerId, LocalDate reviewBy, @Size(max = 255) String tags) {
    }

    record VersionInput(@NotBlank @Size(max = 200000) String body, UUID fileId, LocalDate effectiveDate) {
    }

    record PublishInput(boolean requiresAck, LocalDate dueDate, Boolean materialChange, @Size(max = 500) String note) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record VersionResponse(UUID id, int version, String body, String format, UUID fileId, LocalDate effectiveDate,
                           boolean materialChange, String note, Instant publishedAt) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record PolicyResponse(UUID id, String kind, String title, String category, List<UUID> departmentIds, UUID ownerId,
                          boolean requiresAck, LocalDate ackDue, LocalDate reviewBy, String tags, Integer currentVersion,
                          Instant publishedAt, Boolean acknowledgedByMe, Boolean canEdit, VersionResponse current,
                          VersionResponse draft, String excerpt) {
    }

    record DiffLine(String op, String text) {
    }

    record AckRow(UUID employeeId, String name, Integer version, Instant acknowledgedAt) {
    }

    record AckReport(UUID policyId, int version, int audience, int acknowledged, int pct, List<AckRow> done, List<AckRow> pending) {
    }

    private final PolicyRepo policies;
    private final VersionRepo versions;
    private final AckRepo acks;
    private final EmployeeService employeeService;
    private final EmployeeRepository employees;
    private final InboxService inbox;
    private final OrganizationRepository orgs;
    private final AuditService audit;
    private final ApplicationEventPublisher events;

    PolicyService(PolicyRepo policies, VersionRepo versions, AckRepo acks, EmployeeService employeeService,
                  EmployeeRepository employees, InboxService inbox, OrganizationRepository orgs, AuditService audit,
                  ApplicationEventPublisher events) {
        this.policies = policies;
        this.versions = versions;
        this.acks = acks;
        this.employeeService = employeeService;
        this.employees = employees;
        this.inbox = inbox;
        this.orgs = orgs;
        this.audit = audit;
        this.events = events;
    }

    /** PO-04: new hires and people moving department get tasks for policies that need acknowledging. */
    @EventListener
    @Order(2)
    public void onCreated(EmployeeEvents.Created e) {
        assignPending(e.employeeId());
    }

    @EventListener
    public void onDepartmentChanged(EmployeeEvents.DepartmentChanged e) {
        assignPending(e.employeeId());
    }

    /** For dashboards and reports: % of the audience with a valid acknowledgement, per policy needing one. */
    public Map<UUID, Integer> completion() {
        List<Employee> staff = staff();
        return policies.findAllByOrderByTitle().stream().filter(p -> p.requiresAck).collect(Collectors.toMap(TenantEntity::getId, p -> {
            AckReport r = report(p, staff);
            return r.pct();
        }));
    }

    // ---------- Reading ----------

    /** PO-05: only the audience, owner, HR and Org Admin; search leaks nothing else. */
    @Transactional(readOnly = true)
    List<PolicyResponse> list(String q, String kind, String category, UUID departmentId) {
        CurrentUser u = CurrentUser.get();
        Employee me = u.employeeId() == null ? null : employeeService.require(u.employeeId());
        List<Policy> visible = policies.findAllByOrderByTitle().stream().filter(p -> canRead(p, me, u)).toList();
        Map<UUID, Version> current = currentVersions(visible.stream().map(TenantEntity::getId).toList());
        Map<UUID, List<Ack>> myAcks = me == null ? Map.of() : acks.findByEmployeeId(me.getId()).stream().collect(Collectors.groupingBy(a -> a.policyId));
        String needle = q == null || q.isBlank() ? null : q.trim().toLowerCase();
        List<PolicyResponse> out = new ArrayList<>();
        for (Policy p : visible) {
            if (kind != null && !kind.equals(p.kind)) continue;
            if (category != null && !category.equalsIgnoreCase(p.category)) continue;
            if (departmentId != null && !p.departments().isEmpty() && !p.departments().contains(departmentId)) continue;
            Version v = current.get(p.getId());
            if (v == null && !canEdit(p, me, u)) continue; // unpublished: editors only
            String excerpt = null;
            if (needle != null) {
                boolean inTitle = p.title.toLowerCase().contains(needle);
                int at = v == null ? -1 : v.body.toLowerCase().indexOf(needle);
                if (!inTitle && at < 0) continue;
                if (at >= 0) excerpt = v.body.substring(Math.max(0, at - 60), Math.min(v.body.length(), at + needle.length() + 60));
            }
            Boolean acked = p.requiresAck && me != null ? validAck(p, myAcks.getOrDefault(p.getId(), List.of())) : null;
            out.add(response(p, v, null, acked, canEdit(p, me, u), excerpt, false));
        }
        return out;
    }

    @Transactional(readOnly = true)
    PolicyResponse get(UUID id) {
        CurrentUser u = CurrentUser.get();
        Employee me = u.employeeId() == null ? null : employeeService.require(u.employeeId());
        Policy p = readable(id, me, u);
        List<Version> all = versions.findByPolicyIdOrderByVersionDesc(p.getId());
        Version current = all.stream().filter(v -> v.publishedAt != null).findFirst().orElse(null);
        boolean edit = canEdit(p, me, u);
        if (current == null && !edit) throw ApiException.notFound("Policy");
        Version draft = edit ? all.stream().filter(v -> v.publishedAt == null).findFirst().orElse(null) : null;
        Boolean acked = p.requiresAck && me != null ? validAck(p, acks.findByEmployeeId(me.getId()).stream()
                .filter(a -> a.policyId.equals(p.getId())).toList()) : null;
        return response(p, current, draft, acked, edit, null, true);
    }

    @Transactional(readOnly = true)
    List<VersionResponse> versionList(UUID id) {
        CurrentUser u = CurrentUser.get();
        Employee me = u.employeeId() == null ? null : employeeService.require(u.employeeId());
        Policy p = readable(id, me, u);
        boolean edit = canEdit(p, me, u);
        return versions.findByPolicyIdOrderByVersionDesc(p.getId()).stream().filter(v -> edit || v.publishedAt != null)
                .map(PolicyService::version).toList();
    }

    /** Line diff of a version against the one before it. */
    @Transactional(readOnly = true)
    List<DiffLine> diff(UUID id, int v) {
        CurrentUser u = CurrentUser.get();
        Employee me = u.employeeId() == null ? null : employeeService.require(u.employeeId());
        Policy p = readable(id, me, u);
        List<Version> all = versions.findByPolicyIdOrderByVersionDesc(p.getId()).stream()
                .filter(x -> canEdit(p, me, u) || x.publishedAt != null).toList();
        Version target = all.stream().filter(x -> x.version == v).findFirst().orElseThrow(() -> ApiException.notFound("Version"));
        Version before = all.stream().filter(x -> x.version < v).max(Comparator.comparingInt(x -> x.version)).orElse(null);
        return diff(before == null ? List.of() : List.of(before.body.split("\\r?\\n", -1)), List.of(target.body.split("\\r?\\n", -1)));
    }

    @Transactional(readOnly = true)
    List<PolicyResponse> myPending() {
        CurrentUser u = CurrentUser.get();
        Employee me = employeeService.require(u.requireEmployeeId());
        List<Ack> mine = acks.findByEmployeeId(me.getId());
        Map<UUID, Version> current = currentVersions(policies.findAllByOrderByTitle().stream().map(TenantEntity::getId).toList());
        return pendingFor(me, mine, current).stream().map(p -> response(p, current.get(p.getId()), null, false, false, null, false)).toList();
    }

    // ---------- Writing ----------

    @Transactional
    PolicyResponse create(PolicyInput in) {
        CurrentUser u = CurrentUser.get();
        requireAuthor(in.kind(), in.departmentIds(), u);
        Policy p = new Policy();
        p.kind = in.kind();
        p.title = in.title().trim();
        p.category = in.category();
        p.departmentIds = csv(in.departmentIds());
        p.ownerId = in.ownerId() != null ? employeeService.require(in.ownerId()).getId() : u.employeeId();
        p.reviewBy = in.reviewBy();
        p.tags = in.tags();
        policies.save(p);
        Version v = new Version();
        v.policyId = p.getId();
        v.version = 1;
        v.body = in.body() == null ? "" : in.body();
        versions.save(v);
        audit.record("policy.create", "policy", p.getId(), p.title);
        return response(p, null, v, null, true, null, true);
    }

    @Transactional
    PolicyResponse patch(UUID id, PolicyPatch in) {
        Policy p = editable(id);
        if (in.title() != null) p.title = in.title().trim();
        if (in.category() != null) p.category = in.category();
        if (in.departmentIds() != null) {
            requireAuthor(p.kind, in.departmentIds(), CurrentUser.get());
            p.departmentIds = csv(in.departmentIds());
        }
        if (in.ownerId() != null) p.ownerId = employeeService.require(in.ownerId()).getId();
        if (in.reviewBy() != null) p.reviewBy = in.reviewBy();
        if (in.tags() != null) p.tags = in.tags();
        audit.record("policy.update", "policy", p.getId(), null);
        return get(id);
    }

    /** PO-09: soft; history and acknowledgements stay. */
    @Transactional
    void delete(UUID id) {
        Policy p = editable(id);
        p.deletedAt = Instant.now();
        audit.record("policy.delete", "policy", p.getId(), p.title);
    }

    /** One draft at a time: creates it or replaces its text. Published versions never change (PO-01). */
    @Transactional
    VersionResponse saveDraft(UUID id, VersionInput in) {
        Policy p = editable(id);
        List<Version> all = versions.findByPolicyIdOrderByVersionDesc(p.getId());
        Version draft = all.stream().filter(v -> v.publishedAt == null).findFirst().orElseGet(() -> {
            Version n = new Version();
            n.policyId = p.getId();
            n.version = all.isEmpty() ? 1 : all.getFirst().version + 1;
            return n;
        });
        draft.body = in.body();
        draft.fileId = in.fileId();
        draft.effectiveDate = in.effectiveDate();
        versions.save(draft);
        return version(draft);
    }

    /** PO-02: a material change resets acknowledgements; the first version is always material. Tasks go to the audience. */
    @Transactional
    VersionResponse publish(UUID versionId, PublishInput in) {
        Version v = versions.findInOrg(versionId).orElseThrow(() -> ApiException.notFound("Version"));
        Policy p = editable(v.policyId);
        if (v.publishedAt != null) throw ApiException.conflict("INVALID_TRANSITION", "This version is already published");
        boolean first = versions.findByPolicyIdOrderByVersionDesc(p.getId()).stream().noneMatch(x -> x.publishedAt != null);
        v.materialChange = first || in.materialChange() == null || in.materialChange();
        v.note = in.note();
        v.publishedAt = Instant.now();
        if (v.effectiveDate == null) v.effectiveDate = orgs.require(CurrentUser.get().orgId()).today();
        p.requiresAck = in.requiresAck();
        p.ackDue = in.dueDate();
        versions.flush();
        List<Employee> audience = staff().stream().filter(p::audience).toList();
        if (v.materialChange) inbox.completeTasks("policy", p.getId(), TaskType.ACK); // older tasks point at an old version
        if (p.requiresAck) {
            List<Ack> existing = acks.findByPolicyId(p.getId());
            for (Employee e : audience) {
                boolean valid = validAck(p, existing.stream().filter(a -> a.employeeId.equals(e.getId())).toList());
                if (!valid) ackTask(p, e.getId());
            }
            inbox.notify(audience.stream().map(Employee::getId).toList(), Event.POLICY_PUBLISHED,
                    "Please read and acknowledge: " + p.title, null, "/policies/" + p.getId());
        }
        audit.record("policy.publish", "policy", p.getId(), "v" + v.version + (v.materialChange ? " material" : " minor"));
        return version(v);
    }

    /** PO-03: the latest version only, by someone in the audience; stores version, time and IP. */
    @Transactional
    void acknowledge(UUID versionId, String ip) {
        CurrentUser u = CurrentUser.get();
        Employee me = employeeService.require(u.requireEmployeeId());
        Version v = versions.findInOrg(versionId).orElseThrow(() -> ApiException.notFound("Version"));
        Policy p = policies.findInOrg(v.policyId).orElseThrow(() -> ApiException.notFound("Policy"));
        if (!p.audience(me)) throw ApiException.notFound("Policy");
        Version latest = currentVersions(List.of(p.getId())).get(p.getId());
        if (latest == null || !latest.getId().equals(v.getId())) {
            throw ApiException.conflict("INVALID_TRANSITION", "Acknowledge the latest version of this document");
        }
        if (acks.findByEmployeeId(me.getId()).stream().noneMatch(a -> a.policyVersionId.equals(v.getId()))) {
            Ack a = new Ack();
            a.policyId = p.getId();
            a.policyVersionId = v.getId();
            a.version = v.version;
            a.employeeId = me.getId();
            a.ip = ip;
            acks.save(a);
            audit.record("policy.acknowledge", "policy", p.getId(), "v" + v.version);
        }
        inbox.completeTasks("policy_ack:" + me.getId(), p.getId());
        if (myPendingCount(me) == 0) events.publishEvent(new ChecklistService.PoliciesSettled(me.getId())); // LC-05
    }

    @Transactional(readOnly = true)
    AckReport acknowledgements(UUID versionId) {
        Version v = versions.findInOrg(versionId).orElseThrow(() -> ApiException.notFound("Version"));
        Policy p = editable(v.policyId);
        return report(p, staff());
    }

    /** PO-08: at most once a day per person and document. */
    @Transactional
    int remind(UUID versionId) {
        Version v = versions.findInOrg(versionId).orElseThrow(() -> ApiException.notFound("Version"));
        Policy p = editable(v.policyId);
        return remindPending(p);
    }

    /** Daily job: 3 days before the due date and when overdue; review-by reminders 30 days ahead to owners. */
    @Transactional
    public void dailyReminders() {
        LocalDate today = orgs.require(CurrentUser.get().orgId()).today();
        for (Policy p : policies.findAllByOrderByTitle()) {
            if (p.requiresAck && p.ackDue != null) {
                long left = ChronoUnit.DAYS.between(today, p.ackDue);
                if (left == 3 || left < 0) remindPending(p);
            }
            if (p.reviewBy != null && p.ownerId != null && ChronoUnit.DAYS.between(today, p.reviewBy) == 30) {
                inbox.notify(p.ownerId, Event.GENERAL, "Review due in 30 days: " + p.title, null, "/policies/" + p.getId());
            }
        }
    }

    // ---------- Internals ----------

    private int remindPending(Policy p) {
        AckReport r = report(p, staff());
        Instant dayAgo = Instant.now().minus(1, ChronoUnit.DAYS);
        int sent = 0;
        for (AckRow row : r.pending()) {
            if (inbox.notifiedSince(row.employeeId(), Event.POLICY_REMINDER, "/policies/" + p.getId(), dayAgo)) continue;
            inbox.notify(row.employeeId(), Event.POLICY_REMINDER, "Reminder: please acknowledge " + p.title, null, "/policies/" + p.getId());
            sent++;
        }
        return sent;
    }

    private void assignPending(UUID employeeId) {
        Employee e = employeeService.require(employeeId);
        List<Ack> mine = acks.findByEmployeeId(e.getId());
        Map<UUID, Version> current = currentVersions(policies.findAllByOrderByTitle().stream().map(TenantEntity::getId).toList());
        List<Policy> pending = pendingFor(e, mine, current);
        for (Policy p : pending) {
            if (!inbox.hasOpenTask("policy_ack:" + e.getId(), p.getId())) ackTask(p, e.getId());
        }
        if (pending.isEmpty()) events.publishEvent(new ChecklistService.PoliciesSettled(e.getId()));
    }

    private void ackTask(Policy p, UUID employeeId) {
        // The resource type carries the person, so completing one person's task leaves the others open.
        inbox.task(NewTask.forPerson(employeeId, TaskType.ACK, "Read and acknowledge: " + p.title, "/policies/" + p.getId(),
                "policy_ack:" + employeeId, p.getId(), null).due(p.ackDue));
    }

    private long myPendingCount(Employee me) {
        Map<UUID, Version> current = currentVersions(policies.findAllByOrderByTitle().stream().map(TenantEntity::getId).toList());
        return pendingFor(me, acks.findByEmployeeId(me.getId()), current).size();
    }

    private List<Policy> pendingFor(Employee e, List<Ack> mine, Map<UUID, Version> current) {
        Map<UUID, List<Ack>> byPolicy = mine.stream().collect(Collectors.groupingBy(a -> a.policyId));
        return policies.findAllByOrderByTitle().stream()
                .filter(p -> p.requiresAck && current.containsKey(p.getId()) && p.audience(e))
                .filter(p -> !validAck(p, byPolicy.getOrDefault(p.getId(), List.of())))
                .toList();
    }

    /** PO-02: valid if its version is at or above the latest material version. */
    private boolean validAck(Policy p, List<Ack> acksForPolicy) {
        int latestMaterial = versions.findByPolicyIdOrderByVersionDesc(p.getId()).stream()
                .filter(v -> v.publishedAt != null && v.materialChange).mapToInt(v -> v.version).max().orElse(Integer.MAX_VALUE);
        return acksForPolicy.stream().anyMatch(a -> a.version >= latestMaterial);
    }

    private AckReport report(Policy p, List<Employee> staff) {
        List<Employee> audience = staff.stream().filter(p::audience).toList();
        Map<UUID, List<Ack>> byEmployee = acks.findByPolicyId(p.getId()).stream().collect(Collectors.groupingBy(a -> a.employeeId));
        List<AckRow> done = new ArrayList<>(), pending = new ArrayList<>();
        for (Employee e : audience) {
            List<Ack> mine = byEmployee.getOrDefault(e.getId(), List.of());
            if (validAck(p, mine)) {
                Ack last = mine.stream().max(Comparator.comparingInt(a -> a.version)).orElseThrow();
                done.add(new AckRow(e.getId(), e.displayName(), last.version, last.acknowledgedAt));
            } else {
                pending.add(new AckRow(e.getId(), e.displayName(), null, null));
            }
        }
        Version current = currentVersions(List.of(p.getId())).get(p.getId());
        int pct = audience.isEmpty() ? 100 : (int) Math.round(done.size() * 100.0 / audience.size());
        return new AckReport(p.getId(), current == null ? 0 : current.version, audience.size(), done.size(), pct, done, pending);
    }

    private Map<UUID, Version> currentVersions(Collection<UUID> policyIds) {
        if (policyIds.isEmpty()) return Map.of();
        return versions.findByPolicyIdInAndPublishedAtIsNotNull(policyIds).stream()
                .collect(Collectors.toMap(v -> v.policyId, Function.identity(), (a, b) -> a.version > b.version ? a : b));
    }

    private List<Employee> staff() {
        return employees.findByStatusNotOrderByFirstName(EmployeeStatus.EXITED).stream()
                .filter(e -> e.getStatus() != EmployeeStatus.ONBOARDING || e.getStartDate() != null).toList();
    }

    private boolean canRead(Policy p, Employee me, CurrentUser u) {
        return u.isHr() || (me != null && (me.getId().equals(p.ownerId) || p.audience(me)));
    }

    /** HR and Org Admin edit everything; a manager edits SOPs for their own department only. */
    private boolean canEdit(Policy p, Employee me, CurrentUser u) {
        if (u.isHr()) return true;
        return "SOP".equals(p.kind) && u.has(Role.MANAGER) && me != null && me.getDepartmentId() != null
                && p.departments().equals(List.of(me.getDepartmentId()));
    }

    private void requireAuthor(String kind, List<UUID> departments, CurrentUser u) {
        if (u.isHr()) return;
        Employee me = u.employeeId() == null ? null : employeeService.require(u.employeeId());
        boolean ok = "SOP".equals(kind) && u.has(Role.MANAGER) && me != null && me.getDepartmentId() != null
                && departments != null && departments.equals(List.of(me.getDepartmentId()));
        if (!ok) throw ApiException.forbidden();
    }

    private Policy readable(UUID id, Employee me, CurrentUser u) {
        Policy p = policies.findInOrg(id).orElseThrow(() -> ApiException.notFound("Policy"));
        if (!canRead(p, me, u)) throw ApiException.notFound("Policy");
        return p;
    }

    private Policy editable(UUID id) {
        CurrentUser u = CurrentUser.get();
        Employee me = u.employeeId() == null ? null : employeeService.require(u.employeeId());
        Policy p = policies.findInOrg(id).orElseThrow(() -> ApiException.notFound("Policy"));
        if (!canEdit(p, me, u)) throw canRead(p, me, u) ? ApiException.forbidden() : ApiException.notFound("Policy");
        return p;
    }

    private static PolicyResponse response(Policy p, Version current, Version draft, Boolean acked, boolean edit,
                                           String excerpt, boolean withBody) {
        return new PolicyResponse(p.getId(), p.kind, p.title, p.category, p.departments(), p.ownerId, p.requiresAck, p.ackDue,
                p.reviewBy, p.tags, current == null ? null : current.version, current == null ? null : current.publishedAt,
                acked, edit, withBody && current != null ? version(current) : null, draft == null ? null : version(draft), excerpt);
    }

    private static VersionResponse version(Version v) {
        return new VersionResponse(v.getId(), v.version, v.body, v.format, v.fileId, v.effectiveDate, v.materialChange, v.note, v.publishedAt);
    }

    private static String csv(List<UUID> ids) {
        return ids == null || ids.isEmpty() ? null : String.join(",", ids.stream().map(UUID::toString).toList());
    }

    /** Longest-common-subsequence line diff: "=", "+" and "-" lines. */
    static List<DiffLine> diff(List<String> a, List<String> b) {
        int[][] lcs = new int[a.size() + 1][b.size() + 1];
        for (int i = a.size() - 1; i >= 0; i--)
            for (int j = b.size() - 1; j >= 0; j--)
                lcs[i][j] = a.get(i).equals(b.get(j)) ? lcs[i + 1][j + 1] + 1 : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
        List<DiffLine> out = new ArrayList<>();
        int i = 0, j = 0;
        while (i < a.size() && j < b.size()) {
            if (a.get(i).equals(b.get(j))) {
                out.add(new DiffLine("=", a.get(i)));
                i++;
                j++;
            } else if (lcs[i + 1][j] >= lcs[i][j + 1]) {
                out.add(new DiffLine("-", a.get(i++)));
            } else {
                out.add(new DiffLine("+", b.get(j++)));
            }
        }
        while (i < a.size()) out.add(new DiffLine("-", a.get(i++)));
        while (j < b.size()) out.add(new DiffLine("+", b.get(j++)));
        return out;
    }

    static Set<String> kinds() {
        return Set.of("POLICY", "SOP");
    }
}
