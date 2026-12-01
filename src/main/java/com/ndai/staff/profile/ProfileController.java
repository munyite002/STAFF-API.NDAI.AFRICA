package com.ndai.staff.profile;

import com.ndai.staff.profile.ProfileService.ChangeRequestInput;
import com.ndai.staff.profile.ProfileService.ChangeRequestResponse;
import com.ndai.staff.profile.ProfileService.DecisionInput;
import com.ndai.staff.profile.ProfileService.RevealRequest;
import com.ndai.staff.profile.ProfileService.RevealResponse;
import com.ndai.staff.profile.ProfileService.StatutoryRequest;
import com.ndai.staff.profile.ProfileService.StatutoryResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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

import java.util.List;
import java.util.UUID;

@Tag(name = "profile")
@RestController
@RequestMapping("/api/v1")
class ProfileController {

    private static final String HR = "hasAnyRole('ORG_ADMIN','HR')";

    private final ProfileService service;

    ProfileController(ProfileService service) {
        this.service = service;
    }

    @Operation(summary = "Statutory ids and payout details, masked. HR, Admin and self; Finance payout fields only")
    @GetMapping("/employees/{id}/statutory")
    ResponseEntity<StatutoryResponse> get(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.get(id));
    }

    @Operation(summary = "Set statutory ids and payout details (Admin, HR). Send only fields that change; blank clears")
    @PutMapping("/employees/{id}/statutory")
    @PreAuthorize(HR)
    ResponseEntity<StatutoryResponse> put(@PathVariable UUID id, @Valid @RequestBody StatutoryRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.put(id, request));
    }

    @Operation(summary = "Show one full value. Audited; at most 30 an hour")
    @PostMapping("/employees/{id}/statutory/reveal")
    ResponseEntity<RevealResponse> reveal(@PathVariable UUID id, @Valid @RequestBody RevealRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.reveal(id, request.field()));
    }

    @Operation(summary = "Ask HR to change my legal name, date of birth, ids or payout details. Send the real new value")
    @PostMapping("/me/profile-change-requests")
    @ResponseStatus(HttpStatus.CREATED)
    ChangeRequestResponse request(@Valid @RequestBody ChangeRequestInput request) {
        return service.request(request);
    }

    @GetMapping("/me/profile-change-requests")
    List<ChangeRequestResponse> mine() {
        return service.mine();
    }

    @Operation(summary = "Change requests by status (default PENDING) (Admin, HR)")
    @GetMapping("/profile-change-requests")
    @PreAuthorize(HR)
    List<ChangeRequestResponse> list(@RequestParam(required = false) String status) {
        return service.list(status);
    }

    @PostMapping("/profile-change-requests/{id}/approve")
    @PreAuthorize(HR)
    ChangeRequestResponse approve(@PathVariable UUID id, @RequestBody(required = false) DecisionInput body) {
        return service.decide(id, true, body == null ? null : body.comment());
    }

    @PostMapping("/profile-change-requests/{id}/reject")
    @PreAuthorize(HR)
    ChangeRequestResponse reject(@PathVariable UUID id, @RequestBody(required = false) DecisionInput body) {
        return service.decide(id, false, body == null ? null : body.comment());
    }
}
