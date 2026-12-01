package com.ndai.staff.leave;

import com.ndai.staff.common.Periods;
import com.ndai.staff.leave.LeaveDtos.AccrualResult;
import com.ndai.staff.leave.LeaveDtos.AdjustmentRequest;
import com.ndai.staff.leave.LeaveDtos.BalanceResponse;
import com.ndai.staff.leave.LeaveDtos.CalendarEntry;
import com.ndai.staff.leave.LeaveDtos.DecisionRequest;
import com.ndai.staff.leave.LeaveDtos.LeaveRequestInput;
import com.ndai.staff.leave.LeaveDtos.LeaveRequestResponse;
import com.ndai.staff.leave.LeaveDtos.LeaveTypeRequest;
import com.ndai.staff.leave.LeaveDtos.LeaveTypeResponse;
import com.ndai.staff.leave.LeaveDtos.LedgerResponse;
import com.ndai.staff.leave.LeaveDtos.PreviewResponse;
import com.ndai.staff.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@Tag(name = "leave")
@RestController
@RequestMapping("/api/v1")
class LeaveController {

    private static final String HR = "hasAnyRole('ORG_ADMIN','HR')";

    private final LeaveService service;
    private final LeaveExtras extras;

    LeaveController(LeaveService service, LeaveExtras extras) {
        this.service = service;
        this.extras = extras;
    }

    // ---------- Types ----------
    @GetMapping("/leave-types")
    List<LeaveTypeResponse> types() {
        return service.listTypes();
    }

    @PostMapping("/leave-types")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(HR)
    LeaveTypeResponse createType(@Valid @RequestBody LeaveTypeRequest request) {
        return service.saveType(null, request);
    }

    @Operation(summary = "Update a leave type (Admin, HR). Set active=false to retire it")
    @PutMapping("/leave-types/{id}")
    @PreAuthorize(HR)
    LeaveTypeResponse updateType(@PathVariable UUID id, @Valid @RequestBody LeaveTypeRequest request) {
        return service.saveType(id, request);
    }

    // ---------- Balances ----------
    @Operation(summary = "My balances per leave type: balance (ledger sum), pending, available = balance - pending")
    @GetMapping("/me/leave/balances")
    List<BalanceResponse> myBalances() {
        return service.balances(CurrentUser.get().requireEmployeeId());
    }

    @GetMapping("/employees/{id}/leave/balances")
    List<BalanceResponse> balances(@PathVariable UUID id) {
        return service.balances(id);
    }

    @Operation(summary = "Ledger rows behind a balance (append-only)")
    @GetMapping("/employees/{id}/leave/ledger")
    List<LedgerResponse> ledger(@PathVariable UUID id, @RequestParam(required = false) UUID leaveTypeId) {
        return service.ledger(id, leaveTypeId);
    }

    @Operation(summary = "Add or remove days by hand, or load an opening balance (Admin, HR). Not on your own balance")
    @PostMapping("/leave/adjustments")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(HR)
    LedgerResponse adjust(@Valid @RequestBody AdjustmentRequest request) {
        return service.adjust(request);
    }

    @Operation(summary = "Run monthly accrual for a finished month, plus this year's grants (Admin, HR). Safe to repeat",
            description = "Also runs automatically at 00:05 on the 1st of each month.")
    @PostMapping("/leave/accruals/run")
    @PreAuthorize(HR)
    AccrualResult runAccrual(@RequestParam String period) {
        return service.runAccrualForMyOrg(Periods.parse(period));
    }

    // ---------- Requests ----------
    @Operation(summary = "Day count, balance after, errors and warnings for a request, without saving it")
    @PostMapping("/leave/requests/preview")
    PreviewResponse preview(@Valid @RequestBody LeaveRequestInput request) {
        return service.preview(request);
    }

    @Operation(summary = "Request leave for myself. asDraft=true saves a draft to submit later")
    @PostMapping("/leave/requests")
    @ResponseStatus(HttpStatus.CREATED)
    LeaveRequestResponse submit(@Valid @RequestBody LeaveRequestInput request, @RequestParam(defaultValue = "false") boolean asDraft) {
        return service.create(request, asDraft);
    }

    @Operation(summary = "Edit my draft")
    @org.springframework.web.bind.annotation.PatchMapping("/leave/requests/{id}")
    LeaveRequestResponse updateDraft(@PathVariable UUID id, @Valid @RequestBody LeaveRequestInput request) {
        return service.updateDraft(id, request);
    }

    @Operation(summary = "Submit my draft (all checks run again)")
    @PostMapping("/leave/requests/{id}/submit")
    LeaveRequestResponse submitDraft(@PathVariable UUID id) {
        return service.submitDraft(id);
    }

    record RecallInput(@jakarta.validation.constraints.NotNull LocalDate returnDate) {
    }

    @Operation(summary = "Recall someone from leave under way (manager, HR). Unused days are refunded")
    @PostMapping("/leave/requests/{id}/recall")
    LeaveRequestResponse recall(@PathVariable UUID id, @Valid @RequestBody RecallInput request) {
        return service.recall(id, request.returnDate());
    }

    // ---------- Delegations and iCal ----------
    @Operation(summary = "My approval delegations (HR: all)")
    @GetMapping("/leave/delegations")
    List<LeaveExtras.DelegationResponse> delegations() {
        return extras.listDelegations();
    }

    @Operation(summary = "Let someone decide my leave approvals between two dates (HR can set one for anyone)")
    @PostMapping("/leave/delegations")
    @ResponseStatus(HttpStatus.CREATED)
    LeaveExtras.DelegationResponse delegate(@Valid @RequestBody LeaveExtras.DelegationInput request) {
        return extras.createDelegation(request);
    }

    @org.springframework.web.bind.annotation.DeleteMapping("/leave/delegations/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteDelegation(@PathVariable UUID id) {
        extras.deleteDelegation(id);
    }

    @Operation(summary = "Create my private calendar feed URL (my approved leave and holidays). Replaces any old one")
    @PostMapping("/me/ical-token")
    java.util.Map<String, String> icalToken(jakarta.servlet.http.HttpServletRequest http) {
        String token = extras.createIcalToken();
        String base = http.getRequestURL().toString().replaceAll("/api/v1/.*$", "");
        return java.util.Map.of("token", token, "url", base + "/api/v1/ical/" + token + ".ics");
    }

    @org.springframework.web.bind.annotation.DeleteMapping("/me/ical-token")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revokeIcal() {
        extras.revokeIcalToken();
    }

    @Operation(summary = "Calendar feed (public, by secret token)")
    @io.swagger.v3.oas.annotations.security.SecurityRequirements
    @GetMapping(value = "/ical/{token}.ics", produces = "text/calendar")
    org.springframework.http.ResponseEntity<String> ical(@PathVariable String token) {
        CurrentUser owner = extras.icalOwner(token).orElseThrow(() -> com.ndai.staff.common.ApiException.notFound("Calendar"));
        String[] body = new String[1];
        com.ndai.staff.common.SystemContext.runAs(owner, () -> body[0] = extras.ical());
        return org.springframework.http.ResponseEntity.ok().header("Cache-Control", "no-store").body(body[0]);
    }

    @Operation(summary = "Leave requests. scope: mine (default) | team | queue (waiting for my decision) | all (HR)")
    @GetMapping("/leave/requests")
    List<LeaveRequestResponse> list(@RequestParam(required = false) String scope,
                                    @RequestParam(required = false) LeaveRequest.Status status) {
        return service.list(scope, status);
    }

    @GetMapping("/leave/requests/{id}")
    LeaveRequestResponse get(@PathVariable UUID id) {
        return service.get(id);
    }

    @Operation(summary = "Approve the current step (manager step: direct manager or Org Admin; HR step: HR or Org Admin)")
    @PostMapping("/leave/requests/{id}/approve")
    LeaveRequestResponse approve(@PathVariable UUID id, @Valid @RequestBody(required = false) DecisionRequest body) {
        return service.decide(id, true, body == null ? null : body.comment());
    }

    @Operation(summary = "Reject the current step. comment of 3+ characters required")
    @PostMapping("/leave/requests/{id}/reject")
    LeaveRequestResponse reject(@PathVariable UUID id, @Valid @RequestBody DecisionRequest body) {
        return service.decide(id, false, body.comment());
    }

    @Operation(summary = "Cancel my pending leave, or approved leave that hasn't started (days are refunded)")
    @PostMapping("/leave/requests/{id}/cancel")
    LeaveRequestResponse cancel(@PathVariable UUID id) {
        return service.cancel(id);
    }

    @Operation(summary = "Team leave calendar. Peers see who is away, not the leave type")
    @GetMapping("/leave/calendar")
    List<CalendarEntry> calendar(@RequestParam LocalDate from, @RequestParam LocalDate to,
                                 @RequestParam(required = false) UUID departmentId) {
        return service.calendar(from, to, departmentId);
    }
}
