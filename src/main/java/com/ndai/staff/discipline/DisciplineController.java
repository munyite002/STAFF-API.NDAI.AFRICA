package com.ndai.staff.discipline;

import com.ndai.staff.discipline.DisciplineService.Acknowledge;
import com.ndai.staff.discipline.DisciplineService.CheckinRequest;
import com.ndai.staff.discipline.DisciplineService.ClosePip;
import com.ndai.staff.discipline.DisciplineService.ExtendPip;
import com.ndai.staff.discipline.DisciplineService.PipPatch;
import com.ndai.staff.discipline.DisciplineService.PipRequest;
import com.ndai.staff.discipline.DisciplineService.PipResponse;
import com.ndai.staff.discipline.DisciplineService.StartPip;
import com.ndai.staff.discipline.DisciplineService.WarningPatch;
import com.ndai.staff.discipline.DisciplineService.WarningRequest;
import com.ndai.staff.discipline.DisciplineService.WarningResponse;
import com.ndai.staff.discipline.DisciplineService.Withdraw;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@Tag(name = "discipline")
@RestController
@RequestMapping("/api/v1")
class DisciplineController {

    private static final String HR = "hasAnyRole('ORG_ADMIN','HR')";

    private final DisciplineService service;

    DisciplineController(DisciplineService service) {
        this.service = service;
    }

    // ---------- PIPs ----------
    @Operation(summary = "Improvement plans. HR: all; managers: reports; employees: their own once started")
    @GetMapping("/pips")
    List<PipResponse> pips(@RequestParam(required = false) UUID employeeId, @RequestParam(required = false) String status) {
        return service.listPips(employeeId, status);
    }

    @GetMapping("/pips/{id}")
    PipResponse pip(@PathVariable UUID id) {
        return service.getPip(id);
    }

    @Operation(summary = "Draft a plan (HR, or a manager for a direct report)")
    @PostMapping("/pips")
    @ResponseStatus(HttpStatus.CREATED)
    PipResponse createPip(@Valid @RequestBody PipRequest request) {
        return service.createPip(request);
    }

    @PatchMapping("/pips/{id}")
    PipResponse patchPip(@PathVariable UUID id, @Valid @RequestBody PipPatch request) {
        return service.patchPip(id, request);
    }

    @Operation(summary = "Start a draft plan (owner, HR): runs 30 days")
    @PostMapping("/pips/{id}/start")
    PipResponse start(@PathVariable UUID id, @RequestBody(required = false) StartPip request) {
        return service.startPip(id, request == null ? null : request.startDate());
    }

    @Operation(summary = "Record a check-in: progress 0-100 per goal. Can't be edited afterwards")
    @PostMapping("/pips/{id}/checkins")
    @ResponseStatus(HttpStatus.CREATED)
    PipResponse checkin(@PathVariable UUID id, @Valid @RequestBody CheckinRequest request) {
        return service.checkin(id, request);
    }

    @PostMapping("/pips/{id}/extend")
    PipResponse extend(@PathVariable UUID id, @Valid @RequestBody ExtendPip request) {
        return service.extendPip(id, request);
    }

    @Operation(summary = "Close a plan as PASSED or FAILED. FAILED issues nothing; nextSteps suggests what's possible")
    @PostMapping("/pips/{id}/close")
    PipResponse close(@PathVariable UUID id, @Valid @RequestBody ClosePip request) {
        return service.closePip(id, request);
    }

    // ---------- Warnings ----------
    @Operation(summary = "Warnings. HR: all; managers: reports; employees: their own once issued")
    @GetMapping("/warnings")
    List<WarningResponse> warnings(@RequestParam(required = false) UUID employeeId, @RequestParam(required = false) String status) {
        return service.listWarnings(employeeId, status);
    }

    @GetMapping("/warnings/{id}")
    WarningResponse warning(@PathVariable UUID id) {
        return service.getWarning(id);
    }

    @Operation(summary = "Draft a warning (HR, or a manager proposing for a direct report)")
    @PostMapping("/warnings")
    @ResponseStatus(HttpStatus.CREATED)
    WarningResponse createWarning(@Valid @RequestBody WarningRequest request) {
        return service.createWarning(request);
    }

    @PatchMapping("/warnings/{id}")
    WarningResponse patchWarning(@PathVariable UUID id, @Valid @RequestBody WarningPatch request) {
        return service.patchWarning(id, request);
    }

    @Operation(summary = "Issue a draft (Admin, HR): 12-month expiry, letter PDF, employee notified")
    @PostMapping("/warnings/{id}/issue")
    @PreAuthorize(HR)
    WarningResponse issue(@PathVariable UUID id) {
        return service.issue(id);
    }

    @PostMapping("/warnings/{id}/withdraw")
    @PreAuthorize(HR)
    WarningResponse withdraw(@PathVariable UUID id, @Valid @RequestBody Withdraw request) {
        return service.withdraw(id, request.reason());
    }

    @Operation(summary = "Acknowledge receipt of my warning (not agreement), with an optional response")
    @PostMapping("/warnings/{id}/acknowledge")
    WarningResponse acknowledge(@PathVariable UUID id, @Valid @RequestBody(required = false) Acknowledge request) {
        return service.acknowledge(id, request == null ? null : request.response());
    }

    @GetMapping("/warnings/{id}/letter")
    ResponseEntity<byte[]> letter(@PathVariable UUID id) {
        return service.letter(id);
    }
}
