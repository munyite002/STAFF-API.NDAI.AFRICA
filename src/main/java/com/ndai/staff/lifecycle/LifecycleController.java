package com.ndai.staff.lifecycle;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ndai.staff.audit.AuditService;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.TenantEntity;
import com.ndai.staff.employee.Employee;
import com.ndai.staff.employee.EmployeeService;
import com.ndai.staff.lifecycle.AssetRepository.Asset;
import com.ndai.staff.lifecycle.ChecklistService.ChecklistResponse;
import com.ndai.staff.lifecycle.ChecklistService.StartRequest;
import com.ndai.staff.lifecycle.ChecklistService.TaskPatch;
import com.ndai.staff.lifecycle.ChecklistService.TaskResponse;
import com.ndai.staff.lifecycle.ChecklistService.TemplateRequest;
import com.ndai.staff.lifecycle.ChecklistService.TemplateResponse;
import com.ndai.staff.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Tag(name = "lifecycle")
@RestController
@RequestMapping("/api/v1")
class LifecycleController {

    private static final String HR = "hasAnyRole('ORG_ADMIN','HR')";

    @Entity(name = "AssetAssignment")
    @Table(name = "asset_assignments")
    static class Assignment extends TenantEntity {
        @Column(name = "asset_id", nullable = false)
        UUID assetId;
        @Column(name = "employee_id", nullable = false)
        UUID employeeId;
        @Column(name = "assigned_at", nullable = false)
        Instant assignedAt = Instant.now();
        @Column(name = "returned_at")
        Instant returnedAt;
        @Column(name = "condition_out")
        String conditionOut;
        @Column(name = "condition_in")
        String conditionIn;
        @Column(name = "created_by")
        UUID createdBy;
    }

    interface AssignmentRepo extends JpaRepository<Assignment, UUID> {
        List<Assignment> findByAssetIdOrderByAssignedAtDesc(UUID assetId);

        Optional<Assignment> findFirstByAssetIdAndReturnedAtIsNull(UUID assetId);
    }

    record AssetRequest(@NotBlank @Size(max = 120) String name, @NotBlank @Size(max = 40) String tag,
                        @Size(max = 80) String serial, @Size(max = 60) String category, @Size(max = 40) String condition) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record AssetResponse(UUID id, String name, String tag, String serial, String category, String condition, String status,
                         UUID assignedTo, List<AssignmentResponse> history) {
    }

    record AssignmentResponse(UUID employeeId, Instant assignedAt, Instant returnedAt, String conditionOut, String conditionIn) {
    }

    record AssignRequest(@NotNull UUID employeeId, @Size(max = 40) String condition) {
    }

    record ReturnRequest(@Size(max = 40) String condition) {
    }

    record WriteOffRequest(@NotBlank @Size(min = 3, max = 500) String reason) {
    }

    private final ChecklistService checklists;
    private final AssetRepository assets;
    private final AssignmentRepo assignments;
    private final EmployeeService employees;
    private final AuditService audit;

    LifecycleController(ChecklistService checklists, AssetRepository assets, AssignmentRepo assignments,
                        EmployeeService employees, AuditService audit) {
        this.checklists = checklists;
        this.assets = assets;
        this.assignments = assignments;
        this.employees = employees;
        this.audit = audit;
    }

    // ---------- Checklist templates ----------
    @GetMapping("/checklist-templates")
    @PreAuthorize(HR)
    List<TemplateResponse> templates() {
        return checklists.listTemplates();
    }

    @Operation(summary = "Create a checklist template. Task roles: HR, IT, MANAGER, EMPLOYEE; dueOffsetDays from the start date or last day")
    @PostMapping("/checklist-templates")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(HR)
    TemplateResponse createTemplate(@Valid @RequestBody TemplateRequest request) {
        return checklists.saveTemplate(null, request);
    }

    @PutMapping("/checklist-templates/{id}")
    @PreAuthorize(HR)
    TemplateResponse updateTemplate(@PathVariable UUID id, @Valid @RequestBody TemplateRequest request) {
        return checklists.saveTemplate(id, request);
    }

    @DeleteMapping("/checklist-templates/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize(HR)
    void deleteTemplate(@PathVariable UUID id) {
        checklists.deleteTemplate(id);
    }

    // ---------- Checklists ----------
    @Operation(summary = "Onboarding/offboarding checklists. HR: all (default OPEN); managers: reports; employees: own tasks")
    @GetMapping("/checklists")
    List<ChecklistResponse> list(@RequestParam(required = false) UUID employeeId, @RequestParam(required = false) String status) {
        return checklists.list(employeeId, status);
    }

    @Operation(summary = "Start a checklist for someone (Admin, HR). New hires get the default onboarding one automatically")
    @PostMapping("/employees/{id}/checklists")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(HR)
    ChecklistResponse start(@PathVariable UUID id, @Valid @RequestBody StartRequest request) {
        return checklists.startManually(id, request);
    }

    @Operation(summary = "Tick a checklist task (assignee or HR). Some need a documentId; clearance needs all assets back")
    @PatchMapping("/checklist-tasks/{id}")
    TaskResponse patchTask(@PathVariable UUID id, @Valid @RequestBody TaskPatch request) {
        return checklists.patchTask(id, request);
    }

    // ---------- Assets ----------
    @Operation(summary = "Assets. HR: all, or one person's with employeeId; managers: reports'; employees: own")
    @GetMapping("/assets")
    @Transactional(readOnly = true)
    List<AssetResponse> listAssets(@RequestParam(required = false) UUID employeeId) {
        CurrentUser u = CurrentUser.get();
        List<Asset> list;
        if (employeeId != null) {
            employees.requireInScope(employeeId, false);
            list = assets.findByAssignedToInOrderByTag(List.of(employeeId));
        } else if (u.isHr()) {
            list = assets.findAllByOrderByTag();
        } else {
            List<UUID> ids = employees.visibleEmployees(false).stream().map(Employee::getId).toList();
            list = ids.isEmpty() ? List.of() : assets.findByAssignedToInOrderByTag(ids);
        }
        return list.stream().map(a -> asset(a, false)).toList();
    }

    @GetMapping("/assets/{id}")
    @PreAuthorize(HR)
    @Transactional(readOnly = true)
    AssetResponse getAsset(@PathVariable UUID id) {
        return asset(require(id), true);
    }

    @PostMapping("/assets")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(HR)
    @Transactional
    AssetResponse createAsset(@Valid @RequestBody AssetRequest r) {
        Asset a = new Asset();
        apply(a, r);
        assets.saveAndFlush(a); // tag unique per org -> 409
        audit.record("asset.create", "asset", a.getId(), a.tag);
        return asset(a, false);
    }

    @PutMapping("/assets/{id}")
    @PreAuthorize(HR)
    @Transactional
    AssetResponse updateAsset(@PathVariable UUID id, @Valid @RequestBody AssetRequest r) {
        Asset a = require(id);
        apply(a, r);
        assets.flush();
        return asset(a, false);
    }

    @Operation(summary = "Delete an asset that was never assigned (otherwise write it off)")
    @DeleteMapping("/assets/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize(HR)
    @Transactional
    void deleteAsset(@PathVariable UUID id) {
        Asset a = require(id);
        if (!assignments.findByAssetIdOrderByAssignedAtDesc(id).isEmpty()) {
            throw ApiException.conflict("INVALID_TRANSITION", "This asset has history. Write it off instead");
        }
        assets.delete(a);
    }

    @PostMapping("/assets/{id}/assign")
    @PreAuthorize(HR)
    @Transactional
    AssetResponse assign(@PathVariable UUID id, @Valid @RequestBody AssignRequest r) {
        Asset a = require(id);
        if (!"AVAILABLE".equals(a.status)) throw ApiException.conflict("INVALID_TRANSITION", "Only an available asset can be assigned");
        Employee e = employees.require(r.employeeId());
        a.status = "ASSIGNED";
        a.assignedTo = e.getId();
        if (r.condition() != null) a.condition = r.condition();
        Assignment x = new Assignment();
        x.assetId = a.getId();
        x.employeeId = e.getId();
        x.conditionOut = a.condition;
        x.createdBy = CurrentUser.get().userId();
        assignments.save(x);
        audit.record("asset.assign", "asset", a.getId(), e.getId().toString());
        return asset(a, true);
    }

    @PostMapping("/assets/{id}/return")
    @PreAuthorize(HR)
    @Transactional
    AssetResponse returnAsset(@PathVariable UUID id, @Valid @RequestBody(required = false) ReturnRequest r) {
        Asset a = require(id);
        if (!"ASSIGNED".equals(a.status)) throw ApiException.conflict("INVALID_TRANSITION", "This asset isn't assigned");
        String condition = r == null ? null : r.condition();
        assignments.findFirstByAssetIdAndReturnedAtIsNull(a.getId()).ifPresent(x -> {
            x.returnedAt = Instant.now();
            x.conditionIn = condition;
        });
        a.status = "AVAILABLE";
        a.assignedTo = null;
        if (condition != null) a.condition = condition;
        audit.record("asset.return", "asset", a.getId(), condition);
        return asset(a, true);
    }

    @PostMapping("/assets/{id}/write-off")
    @PreAuthorize(HR)
    @Transactional
    AssetResponse writeOff(@PathVariable UUID id, @Valid @RequestBody WriteOffRequest r) {
        Asset a = require(id);
        if ("WRITTEN_OFF".equals(a.status)) throw ApiException.conflict("INVALID_TRANSITION", "Already written off");
        assignments.findFirstByAssetIdAndReturnedAtIsNull(a.getId()).ifPresent(x -> {
            x.returnedAt = Instant.now();
            x.conditionIn = "Written off";
        });
        a.status = "WRITTEN_OFF";
        a.assignedTo = null;
        audit.record("asset.write_off", "asset", a.getId(), r.reason());
        return asset(a, true);
    }

    private Asset require(UUID id) {
        return assets.findInOrg(id).orElseThrow(() -> ApiException.notFound("Asset"));
    }

    private static void apply(Asset a, AssetRequest r) {
        a.name = r.name().trim();
        a.tag = r.tag().trim();
        a.serial = r.serial();
        a.category = r.category();
        a.condition = r.condition();
    }

    private AssetResponse asset(Asset a, boolean withHistory) {
        List<AssignmentResponse> history = withHistory ? assignments.findByAssetIdOrderByAssignedAtDesc(a.getId()).stream()
                .map(x -> new AssignmentResponse(x.employeeId, x.assignedAt, x.returnedAt, x.conditionOut, x.conditionIn)).toList() : null;
        return new AssetResponse(a.getId(), a.name, a.tag, a.serial, a.category, a.condition, a.status, a.assignedTo, history);
    }
}
