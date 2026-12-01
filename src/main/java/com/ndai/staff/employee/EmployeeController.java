package com.ndai.staff.employee;

import com.ndai.staff.employee.EmployeeDtos.CreateEmployeeRequest;
import com.ndai.staff.employee.EmployeeDtos.DirectoryCard;
import com.ndai.staff.employee.EmployeeDtos.EmergencyContactRequest;
import com.ndai.staff.employee.EmployeeDtos.EmergencyContactResponse;
import com.ndai.staff.employee.EmployeeDtos.EmployeeResponse;
import com.ndai.staff.employee.EmployeeDtos.MyProfileRequest;
import com.ndai.staff.employee.EmployeeDtos.NextOfKinItem;
import com.ndai.staff.employee.EmployeeDtos.NextOfKinRequest;
import com.ndai.staff.employee.EmployeeDtos.OrgChartNode;
import com.ndai.staff.employee.EmployeeDtos.StatusChangeRequest;
import com.ndai.staff.employee.EmployeeDtos.StatusChangeResponse;
import com.ndai.staff.employee.EmployeeDtos.UpdateEmployeeRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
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

import java.util.List;
import java.util.UUID;

@Tag(name = "people")
@RestController
@RequestMapping("/api/v1")
class EmployeeController {

    private static final String HR = "hasAnyRole('ORG_ADMIN','HR')";

    private final EmployeeService service;

    EmployeeController(EmployeeService service) {
        this.service = service;
    }

    @Operation(summary = "List employees. HR/Admin see everyone; managers themselves and direct reports; others themselves",
            description = "page starts at 1. sort e.g. lastName,asc")
    @GetMapping("/employees")
    PagedModel<EmployeeResponse> list(@RequestParam(required = false) String q,
                                      @RequestParam(required = false) UUID departmentId,
                                      @RequestParam(required = false) EmployeeStatus status,
                                      @RequestParam(required = false) UUID managerId,
                                      @PageableDefault(sort = "firstName", direction = Sort.Direction.ASC) Pageable pageable) {
        return new PagedModel<>(service.list(q, departmentId, status, managerId, pageable));
    }

    @Operation(summary = "Create an employee (Admin, HR). Employee number is assigned automatically")
    @PostMapping("/employees")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(HR)
    EmployeeResponse create(@Valid @RequestBody CreateEmployeeRequest request) {
        return service.create(request);
    }

    @GetMapping("/employees/{id}")
    EmployeeResponse get(@PathVariable UUID id) {
        return service.get(id);
    }

    @Operation(summary = "Update an employee (Admin, HR). Send only changed fields")
    @PatchMapping("/employees/{id}")
    @PreAuthorize(HR)
    EmployeeResponse update(@PathVariable UUID id, @Valid @RequestBody UpdateEmployeeRequest request) {
        return service.update(id, request);
    }

    @Operation(summary = "Soft-delete an employee who is still ONBOARDING (Admin, HR)")
    @DeleteMapping("/employees/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize(HR)
    void delete(@PathVariable UUID id) {
        service.delete(id);
    }

    @Operation(summary = "Change employment status (Admin, HR). Allowed: ONBOARDING→PROBATION|ACTIVE, "
            + "PROBATION→ACTIVE|PROBATION|EXITED, ACTIVE→ON_NOTICE|SUSPENDED, SUSPENDED→ACTIVE|EXITED, ON_NOTICE→EXITED")
    @PostMapping("/employees/{id}/status")
    @PreAuthorize(HR)
    EmployeeResponse changeStatus(@PathVariable UUID id, @Valid @RequestBody StatusChangeRequest request) {
        return service.changeStatus(id, request);
    }

    @GetMapping("/employees/{id}/status-history")
    @PreAuthorize(HR)
    List<StatusChangeResponse> statusHistory(@PathVariable UUID id) {
        return service.statusHistory(id);
    }

    @Operation(summary = "Company directory: cards for everyone in the org")
    @GetMapping("/directory")
    List<DirectoryCard> directory(@RequestParam(required = false) String q, @RequestParam(required = false) UUID departmentId) {
        return service.directory(q, departmentId);
    }

    @Operation(summary = "Org chart: everyone with their managerId; build the tree on the client")
    @GetMapping("/employees/org-chart")
    List<OrgChartNode> orgChart() {
        return service.orgChart();
    }

    @Operation(summary = "Person page header: details, department, position, manager, profile completeness, visible tabs")
    @GetMapping("/employees/{id}/summary")
    EmployeeDtos.Summary summary(@PathVariable UUID id) {
        return service.summary(id);
    }

    @Operation(summary = "Upload my profile photo (JPG/PNG). Resized to 512 px; image metadata is removed")
    @PostMapping(value = "/me/photo", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    EmployeeResponse uploadPhoto(@org.springframework.web.bind.annotation.RequestPart("file")
                                 org.springframework.web.multipart.MultipartFile file) throws java.io.IOException {
        return service.uploadMyPhoto(file.getBytes(), file.getOriginalFilename());
    }

    @Operation(summary = "Profile photo image (anyone in the org)")
    @GetMapping("/employees/{id}/photo")
    org.springframework.http.ResponseEntity<byte[]> photo(@PathVariable UUID id) {
        return service.photo(id);
    }

    @Operation(summary = "Update my own contact details, bio and birthday visibility")
    @PatchMapping("/me/profile")
    EmployeeResponse updateMyProfile(@Valid @RequestBody MyProfileRequest request) {
        return service.updateMyProfile(request);
    }

    // ---------- Emergency contacts ----------
    @GetMapping("/employees/{id}/emergency-contacts")
    List<EmergencyContactResponse> contacts(@PathVariable UUID id) {
        return service.contacts(id);
    }

    @PostMapping("/employees/{id}/emergency-contacts")
    @ResponseStatus(HttpStatus.CREATED)
    EmergencyContactResponse addContact(@PathVariable UUID id, @Valid @RequestBody EmergencyContactRequest request) {
        return service.addContact(id, request);
    }

    @PutMapping("/employees/{id}/emergency-contacts/{contactId}")
    EmergencyContactResponse updateContact(@PathVariable UUID id, @PathVariable UUID contactId,
                                           @Valid @RequestBody EmergencyContactRequest request) {
        return service.updateContact(id, contactId, request);
    }

    @DeleteMapping("/employees/{id}/emergency-contacts/{contactId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteContact(@PathVariable UUID id, @PathVariable UUID contactId) {
        service.deleteContact(id, contactId);
    }

    // ---------- Next of kin ----------
    @GetMapping("/employees/{id}/next-of-kin")
    List<NextOfKinItem> nextOfKin(@PathVariable UUID id) {
        return service.nextOfKin(id);
    }

    @Operation(summary = "Replace the next-of-kin list. Shares must total 100")
    @PutMapping("/employees/{id}/next-of-kin")
    List<NextOfKinItem> replaceNextOfKin(@PathVariable UUID id, @Valid @RequestBody NextOfKinRequest request) {
        return service.replaceNextOfKin(id, request.items());
    }
}
