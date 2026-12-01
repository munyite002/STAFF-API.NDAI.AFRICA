package com.ndai.staff.lifecycle;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ndai.staff.audit.AuditService;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.Json;
import com.ndai.staff.common.TenantEntity;
import com.ndai.staff.employee.Employee;
import com.ndai.staff.employee.EmployeeEvents;
import com.ndai.staff.employee.EmployeeRepository;
import com.ndai.staff.employee.EmployeeService;
import com.ndai.staff.inbox.Event;
import com.ndai.staff.inbox.InboxService;
import com.ndai.staff.inbox.InboxService.NewTask;
import com.ndai.staff.inbox.TaskType;
import com.ndai.staff.org.Organization;
import com.ndai.staff.org.OrganizationRepository;
import com.ndai.staff.security.CurrentUser;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Onboarding and offboarding checklists (spec 8.3). */
@Service
public class ChecklistService {

    // ---------- Records ----------
    @Entity(name = "ChecklistTemplate")
    @Table(name = "checklist_templates")
    static class Template extends TenantEntity {
        @Column(nullable = false)
        String kind;
        @Column(nullable = false)
        String name;
        /** JSON list of TaskDef. */
        @Column(nullable = false)
        String tasks;
        @Column(name = "is_default", nullable = false)
        boolean isDefault;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    @Entity(name = "Checklist")
    @Table(name = "checklists")
    static class Checklist extends TenantEntity {
        @Column(name = "employee_id", nullable = false)
        UUID employeeId;
        @Column(name = "template_id")
        UUID templateId;
        @Column(nullable = false)
        String kind;
        @Column(nullable = false)
        String status = "OPEN";
        @Column(name = "anchor_date", nullable = false)
        LocalDate anchorDate;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    @Entity(name = "ChecklistTask")
    @Table(name = "checklist_tasks")
    static class ChecklistTask extends TenantEntity {
        @Column(name = "checklist_id", nullable = false)
        UUID checklistId;
        @Column(nullable = false)
        String title;
        @Column(name = "assignee_role", nullable = false)
        String assigneeRole;
        @Column(name = "assignee_id")
        UUID assigneeId;
        @Column(name = "due_date")
        LocalDate dueDate;
        @Column(name = "requires_document", nullable = false)
        boolean requiresDocument;
        @Column(nullable = false)
        boolean clearance;
        @Column(name = "auto_policies", nullable = false)
        boolean autoPolicies;
        @Column(name = "document_id")
        UUID documentId;
        @Column(name = "done_at")
        Instant doneAt;
        @Column(name = "done_by")
        UUID doneBy;
        @Column(nullable = false)
        int sort;
    }

    interface TemplateRepo extends JpaRepository<Template, UUID> {
        List<Template> findAllByOrderByKindAscNameAsc();

        @Query("select t from ChecklistTemplate t where t.kind = :kind and t.isDefault = true")
        List<Template> findDefault(String kind);
    }

    interface ChecklistRepo extends JpaRepository<Checklist, UUID> {
        @Query("select c from Checklist c where c.employeeId = :employeeId and c.kind = :kind and c.status = 'OPEN'")
        Optional<Checklist> findOpen(UUID employeeId, String kind);

        List<Checklist> findByEmployeeIdOrderByCreatedAtDesc(UUID employeeId);

        List<Checklist> findByEmployeeIdInOrderByCreatedAtDesc(Collection<UUID> employeeIds);

        List<Checklist> findByStatusOrderByCreatedAtDesc(String status);
    }

    interface TaskRepo extends JpaRepository<ChecklistTask, UUID> {
        List<ChecklistTask> findByChecklistIdOrderBySort(UUID checklistId);

        List<ChecklistTask> findByChecklistIdInOrderBySort(Collection<UUID> checklistIds);

        @Query("select t from ChecklistTask t where t.id = :id")
        Optional<ChecklistTask> findInOrg(UUID id);
    }

    // ---------- DTOs ----------
    record TaskDef(@NotBlank @Size(max = 200) String title,
                   @NotNull @Pattern(regexp = "HR|IT|MANAGER|EMPLOYEE") String assigneeRole,
                   @Min(-365) @Max(365) int dueOffsetDays, boolean requiresDocument, boolean clearance, boolean autoPolicies) {
    }

    record TemplateRequest(@NotNull @Pattern(regexp = "ONBOARDING|OFFBOARDING") String kind,
                           @NotBlank @Size(max = 120) String name, @NotEmpty List<@Valid TaskDef> tasks, boolean isDefault) {
    }

    record TemplateResponse(UUID id, String kind, String name, List<TaskDef> tasks, boolean isDefault) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record TaskResponse(UUID id, String title, String assigneeRole, UUID assigneeId, LocalDate dueDate,
                        boolean requiresDocument, boolean clearance, UUID documentId, Instant doneAt, boolean canComplete) {
    }

    record ChecklistResponse(UUID id, UUID employeeId, String employeeName, String kind, String status, LocalDate anchorDate,
                             int done, int total, List<TaskResponse> tasks) {
    }

    record StartRequest(UUID templateId, @NotNull @Pattern(regexp = "ONBOARDING|OFFBOARDING") String kind, LocalDate anchorDate) {
    }

    record TaskPatch(@NotNull Boolean done, UUID documentId) {
    }

    /** Published by the policy module when someone has nothing left to acknowledge (LC-05). */
    public record PoliciesSettled(UUID employeeId) {
    }

    private final TemplateRepo templates;
    private final ChecklistRepo checklists;
    private final TaskRepo tasks;
    private final EmployeeService employeeService;
    private final EmployeeRepository employees;
    private final AssetRepository assets;
    private final OrganizationRepository orgs;
    private final InboxService inbox;
    private final AuditService audit;

    ChecklistService(TemplateRepo templates, ChecklistRepo checklists, TaskRepo tasks, EmployeeService employeeService,
                     EmployeeRepository employees, AssetRepository assets, OrganizationRepository orgs, InboxService inbox,
                     AuditService audit) {
        this.templates = templates;
        this.checklists = checklists;
        this.tasks = tasks;
        this.employeeService = employeeService;
        this.employees = employees;
        this.assets = assets;
        this.orgs = orgs;
        this.inbox = inbox;
        this.audit = audit;
    }

    // ---------- Seed ----------

    /** Spec 8.3 examples; runs at signup with organization_id set explicitly. */
    public void seedDefaults(UUID orgId) {
        saveSeed(orgId, "ONBOARDING", "Standard onboarding", List.of(
                new TaskDef("Send offer letter", "HR", -7, false, false, false),
                new TaskDef("Collect ID, KRA, NSSF and SHA numbers", "HR", -3, false, false, false),
                new TaskDef("Sign contract", "HR", 0, true, false, false),
                new TaskDef("Create email and accounts", "IT", -1, false, false, false),
                new TaskDef("Assign laptop", "IT", 0, false, false, false),
                new TaskDef("Acknowledge policies", "EMPLOYEE", 7, false, false, true),
                new TaskDef("Introduce a first-week buddy", "MANAGER", 0, false, false, false),
                new TaskDef("30-day check-in", "MANAGER", 30, false, false, false),
                new TaskDef("Probation review", "MANAGER", 76, false, false, false)));
        saveSeed(orgId, "OFFBOARDING", "Standard offboarding", List.of(
                new TaskDef("Record resignation or termination letter", "HR", -30, true, false, false),
                new TaskDef("Compute final leave balance for Finance", "HR", -7, false, false, false),
                new TaskDef("Write handover notes", "EMPLOYEE", -5, false, false, false),
                new TaskDef("Return company assets", "EMPLOYEE", -1, false, false, false),
                new TaskDef("Revoke accounts and access", "IT", 0, false, false, false),
                new TaskDef("Exit interview", "HR", -2, false, false, false),
                new TaskDef("Clearance sign-off", "HR", 0, false, true, false),
                new TaskDef("Issue certificate of service", "HR", 1, false, false, false)));
    }

    private void saveSeed(UUID orgId, String kind, String name, List<TaskDef> defs) {
        Template t = new Template();
        t.assignOrg(orgId);
        t.kind = kind;
        t.name = name;
        t.tasks = Json.write(defs);
        t.isDefault = true;
        templates.save(t);
    }

    // ---------- Event listeners ----------

    /** New hire: start the default onboarding checklist (LC-01). Runs before the policy listener. */
    @EventListener
    @Order(1)
    public void onCreated(EmployeeEvents.Created event) {
        Employee e = employeeService.require(event.employeeId());
        startDefaultIfNone(e.getId(), "ONBOARDING", e.getStartDate());
    }

    /** LC-03: moving the start date moves open onboarding due dates. */
    @EventListener
    public void onStartDateMoved(EmployeeEvents.StartDateMoved event) {
        checklists.findOpen(event.employeeId(), "ONBOARDING").ifPresent(c -> {
            c.anchorDate = c.anchorDate.plusDays(event.days());
            tasks.findByChecklistIdOrderBySort(c.getId()).stream().filter(t -> t.doneAt == null && t.dueDate != null)
                    .forEach(t -> t.dueDate = t.dueDate.plusDays(event.days()));
        });
    }

    /** LC-05: "Acknowledge policies" completes itself when nothing is pending. */
    @EventListener
    public void onPoliciesSettled(PoliciesSettled event) {
        for (Checklist c : checklists.findByEmployeeIdOrderByCreatedAtDesc(event.employeeId())) {
            if (!"OPEN".equals(c.status)) continue;
            for (ChecklistTask t : tasks.findByChecklistIdOrderBySort(c.getId())) {
                if (t.autoPolicies && t.doneAt == null) complete(t, c, null);
            }
        }
    }

    // ---------- For other modules ----------

    /** Starts the org's default checklist of this kind unless one is already running. */
    public void startDefaultIfNone(UUID employeeId, String kind, LocalDate anchor) {
        if (checklists.findOpen(employeeId, kind).isPresent()) return;
        templates.findDefault(kind).stream().findFirst().ifPresent(t -> start(employeeId, t, anchor));
    }

    // ---------- Endpoints ----------

    @Transactional(readOnly = true)
    List<TemplateResponse> listTemplates() {
        return templates.findAllByOrderByKindAscNameAsc().stream().map(ChecklistService::templateResponse).toList();
    }

    @Transactional
    TemplateResponse saveTemplate(UUID id, TemplateRequest r) {
        Template t = id == null ? new Template() : TenantEntity.owned(templates.findById(id), "Checklist template");
        t.kind = r.kind();
        t.name = r.name().trim();
        t.tasks = Json.write(r.tasks());
        if (r.isDefault()) templates.findDefault(r.kind()).stream().filter(o -> !o.getId().equals(t.getId())).forEach(o -> o.isDefault = false);
        t.isDefault = r.isDefault();
        templates.save(t);
        audit.record("checklist_template.save", "checklist_template", t.getId(), t.name);
        return templateResponse(t);
    }

    @Transactional
    void deleteTemplate(UUID id) {
        Template t = TenantEntity.owned(templates.findById(id), "Checklist template");
        templates.delete(t);
        templates.flush(); // in use by a checklist: FK violation, 409
    }

    /** HR sees everyone's; managers their reports'; employees their own. */
    @Transactional(readOnly = true)
    List<ChecklistResponse> list(UUID employeeId, String status) {
        CurrentUser u = CurrentUser.get();
        List<Checklist> found;
        if (employeeId != null) {
            employeeService.requireInScope(employeeId, false);
            found = checklists.findByEmployeeIdOrderByCreatedAtDesc(employeeId);
        } else if (u.isHr()) {
            found = checklists.findByStatusOrderByCreatedAtDesc(status == null ? "OPEN" : status);
        } else {
            List<UUID> ids = employeeService.visibleEmployees(false).stream().map(Employee::getId).toList();
            found = ids.isEmpty() ? List.of() : checklists.findByEmployeeIdInOrderByCreatedAtDesc(ids);
        }
        if (status != null) found = found.stream().filter(c -> c.status.equals(status)).toList();
        return responses(found, u);
    }

    @Transactional
    ChecklistResponse startManually(UUID employeeId, StartRequest r) {
        Employee e = employeeService.require(employeeId);
        if (checklists.findOpen(employeeId, r.kind()).isPresent()) {
            throw ApiException.conflict("DUPLICATE", "A " + r.kind().toLowerCase() + " checklist is already running");
        }
        Template t = r.templateId() != null ? TenantEntity.owned(templates.findById(r.templateId()), "Checklist template")
                : templates.findDefault(r.kind()).stream().findFirst().orElseThrow(() -> ApiException.notFound("Default template"));
        LocalDate anchor = r.anchorDate() != null ? r.anchorDate()
                : "ONBOARDING".equals(r.kind()) ? e.getStartDate()
                : e.getLastWorkingDay() != null ? e.getLastWorkingDay() : orgs.require(CurrentUser.get().orgId()).today();
        Checklist c = start(employeeId, t, anchor);
        return responses(List.of(c), CurrentUser.get()).getFirst();
    }

    @Transactional
    TaskResponse patchTask(UUID taskId, TaskPatch p) {
        CurrentUser u = CurrentUser.get();
        ChecklistTask t = tasks.findInOrg(taskId).orElseThrow(() -> ApiException.notFound("Checklist task"));
        Checklist c = checklists.findById(t.checklistId).orElseThrow();
        if (!canComplete(t, u)) throw ApiException.notFound("Checklist task");
        if (p.done()) {
            if (t.requiresDocument) {
                UUID doc = p.documentId() != null ? p.documentId() : t.documentId;
                if (doc == null) throw ApiException.unprocessable("DOCUMENT_REQUIRED", "Attach the document to complete this task"); // LC-02
                t.documentId = doc;
            }
            if (t.clearance && assets.existsByAssignedTo(c.employeeId)) {
                throw ApiException.conflict("ASSETS_OUTSTANDING", "Assets are still assigned to this person"); // LC-04
            }
            complete(t, c, u.userId());
        } else {
            t.doneAt = null;
            t.doneBy = null;
            c.status = "OPEN";
        }
        return taskResponse(t, u);
    }

    // ---------- Internals ----------

    private Checklist start(UUID employeeId, Template template, LocalDate anchor) {
        Employee e = employeeService.require(employeeId);
        Organization org = orgs.require(CurrentUser.get().orgId());
        Checklist c = new Checklist();
        c.employeeId = employeeId;
        c.templateId = template.getId();
        c.kind = template.kind;
        c.anchorDate = anchor;
        checklists.saveAndFlush(c); // one open per kind (uk_checklists_open)
        List<TaskDef> defs = Json.read(template.tasks, new TypeReference<List<TaskDef>>() {
        });
        int i = 0;
        for (TaskDef d : defs) {
            ChecklistTask t = new ChecklistTask();
            t.checklistId = c.getId();
            t.title = d.title();
            t.dueDate = anchor.plusDays(d.dueOffsetDays());
            t.requiresDocument = d.requiresDocument();
            t.clearance = d.clearance();
            t.autoPolicies = d.autoPolicies();
            t.sort = i++;
            // Who does it (D-11): IT is the org's named IT person, else Org Admins; no manager goes to HR.
            switch (d.assigneeRole()) {
                case "EMPLOYEE" -> { t.assigneeRole = "EMPLOYEE"; t.assigneeId = employeeId; }
                case "MANAGER" -> {
                    t.assigneeRole = e.getManagerId() != null ? "MANAGER" : "HR";
                    t.assigneeId = e.getManagerId();
                }
                case "IT" -> {
                    t.assigneeRole = org.getItAssigneeId() != null ? "IT" : "ORG_ADMIN";
                    t.assigneeId = org.getItAssigneeId();
                }
                default -> t.assigneeRole = "HR";
            }
            tasks.save(t);
            String title = t.title + " (" + e.displayName() + ")";
            String link = "/lifecycle/" + c.getId();
            UUID subject = "EMPLOYEE".equals(t.assigneeRole) ? null : employeeId;
            NewTask inboxTask = t.assigneeId != null
                    ? NewTask.forPerson(t.assigneeId, TaskType.CHECKLIST, title, link, "checklist_task", t.getId(), subject)
                    : NewTask.forRole(t.assigneeRole, TaskType.CHECKLIST, title, link, "checklist_task", t.getId(), subject);
            inbox.task(inboxTask.due(t.dueDate));
            if (t.assigneeId != null) inbox.notify(t.assigneeId, Event.CHECKLIST_TASK, "New task: " + title, null, link);
        }
        audit.record("checklist.start", "employee", employeeId, c.kind);
        return c;
    }

    private void complete(ChecklistTask t, Checklist c, UUID by) {
        t.doneAt = Instant.now();
        t.doneBy = by;
        inbox.completeTasks("checklist_task", t.getId());
        if (tasks.findByChecklistIdOrderBySort(c.getId()).stream().allMatch(x -> x.doneAt != null)) c.status = "DONE";
    }

    private static boolean canComplete(ChecklistTask t, CurrentUser u) {
        if (u.isHr()) return true;
        if (u.isSelf(t.assigneeId)) return true;
        return "ORG_ADMIN".equals(t.assigneeRole) && u.isAdmin();
    }

    private List<ChecklistResponse> responses(List<Checklist> list, CurrentUser u) {
        if (list.isEmpty()) return List.of();
        Map<UUID, List<ChecklistTask>> byChecklist = tasks.findByChecklistIdInOrderBySort(list.stream().map(TenantEntity::getId).toList())
                .stream().collect(Collectors.groupingBy(t -> t.checklistId));
        Map<UUID, Employee> people = employees.findByIdIn(list.stream().map(c -> c.employeeId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(Employee::getId, Function.identity()));
        return list.stream().map(c -> {
            List<ChecklistTask> ts = byChecklist.getOrDefault(c.getId(), List.of());
            boolean employeeView = u.isSelf(c.employeeId) && !u.isHr();
            List<TaskResponse> shown = ts.stream()
                    .filter(t -> !employeeView || "EMPLOYEE".equals(t.assigneeRole)) // employees see their own tasks
                    .map(t -> taskResponse(t, u)).toList();
            Employee e = people.get(c.employeeId);
            return new ChecklistResponse(c.getId(), c.employeeId, e == null ? null : e.displayName(), c.kind, c.status,
                    c.anchorDate, (int) ts.stream().filter(t -> t.doneAt != null).count(), ts.size(), shown);
        }).toList();
    }

    private static TaskResponse taskResponse(ChecklistTask t, CurrentUser u) {
        return new TaskResponse(t.getId(), t.title, t.assigneeRole, t.assigneeId, t.dueDate, t.requiresDocument,
                t.clearance, t.documentId, t.doneAt, canComplete(t, u));
    }

    private static TemplateResponse templateResponse(Template t) {
        return new TemplateResponse(t.getId(), t.kind, t.name, Json.read(t.tasks, new TypeReference<List<TaskDef>>() {
        }), t.isDefault);
    }
}
