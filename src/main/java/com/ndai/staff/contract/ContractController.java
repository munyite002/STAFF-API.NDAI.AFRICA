package com.ndai.staff.contract;

import com.ndai.staff.contract.ContractService.ContractPatch;
import com.ndai.staff.contract.ContractService.ContractRequest;
import com.ndai.staff.contract.ContractService.ContractResponse;
import com.ndai.staff.contract.ContractService.ExitRequest;
import com.ndai.staff.contract.ContractService.ExitResponse;
import com.ndai.staff.contract.ContractService.ExtendRequest;
import com.ndai.staff.contract.ContractService.RecommendationRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@Tag(name = "contracts")
@RestController
@RequestMapping("/api/v1")
class ContractController {

    private static final String HR = "hasAnyRole('ORG_ADMIN','HR')";

    private final ContractService service;

    ContractController(ContractService service) {
        this.service = service;
    }

    @Operation(summary = "Contract history, newest first. Basic pay only for HR, Admin, Finance and self")
    @GetMapping("/employees/{id}/contracts")
    List<ContractResponse> list(@PathVariable UUID id) {
        return service.list(id);
    }

    @Operation(summary = "Add a contract; it becomes the current one (Admin, HR)")
    @PostMapping("/employees/{id}/contracts")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(HR)
    ContractResponse create(@PathVariable UUID id, @Valid @RequestBody ContractRequest request) {
        return service.create(id, request);
    }

    @PatchMapping("/contracts/{id}")
    @PreAuthorize(HR)
    ContractResponse patch(@PathVariable UUID id, @Valid @RequestBody ContractPatch request) {
        return service.patch(id, request);
    }

    @Operation(summary = "Manager's recommendation before HR decides: CONFIRM, EXTEND or TERMINATE")
    @PostMapping("/contracts/{id}/probation-recommendation")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void recommend(@PathVariable UUID id, @Valid @RequestBody RecommendationRequest request) {
        service.recommend(id, request);
    }

    @Operation(summary = "Confirm probation (Admin, HR): status ACTIVE and a confirmation letter in documents")
    @PostMapping("/contracts/{id}/confirm-probation")
    @PreAuthorize(HR)
    ContractResponse confirm(@PathVariable UUID id) {
        return service.confirm(id);
    }

    @Operation(summary = "Extend probation (Admin, HR). Over 6 months total returns a warning")
    @PostMapping("/contracts/{id}/extend-probation")
    @PreAuthorize(HR)
    ContractResponse extend(@PathVariable UUID id, @Valid @RequestBody ExtendRequest request) {
        return service.extend(id, request);
    }

    @Operation(summary = "Record an exit (Admin, HR): final leave days, suggested payout, notice and offboarding checklist")
    @PostMapping("/employees/{id}/exit")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(HR)
    ExitResponse exit(@PathVariable UUID id, @Valid @RequestBody ExitRequest request) {
        return service.exit(id, request);
    }

    @GetMapping("/employees/{id}/exit")
    @PreAuthorize("hasAnyRole('ORG_ADMIN','HR','FINANCE')")
    ExitResponse getExit(@PathVariable UUID id) {
        return service.getExit(id);
    }
}
