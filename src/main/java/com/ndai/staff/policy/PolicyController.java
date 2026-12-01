package com.ndai.staff.policy;

import com.ndai.staff.policy.PolicyService.AckReport;
import com.ndai.staff.policy.PolicyService.DiffLine;
import com.ndai.staff.policy.PolicyService.PolicyInput;
import com.ndai.staff.policy.PolicyService.PolicyPatch;
import com.ndai.staff.policy.PolicyService.PolicyResponse;
import com.ndai.staff.policy.PolicyService.PublishInput;
import com.ndai.staff.policy.PolicyService.VersionInput;
import com.ndai.staff.policy.PolicyService.VersionResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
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
import java.util.Map;
import java.util.UUID;

@Tag(name = "policies")
@RestController
@RequestMapping("/api/v1")
class PolicyController {

    private final PolicyService service;

    PolicyController(PolicyService service) {
        this.service = service;
    }

    @Operation(summary = "Policies and SOPs I can read. q searches titles and bodies; excerpt shows the match")
    @GetMapping("/policies")
    List<PolicyResponse> list(@RequestParam(required = false) String q, @RequestParam(required = false) String kind,
                              @RequestParam(required = false) String category, @RequestParam(required = false) UUID departmentId) {
        return service.list(q, kind, category, departmentId);
    }

    @Operation(summary = "Create a policy (Admin, HR) or a department SOP (its manager). Starts with a draft version 1")
    @PostMapping("/policies")
    @ResponseStatus(HttpStatus.CREATED)
    PolicyResponse create(@Valid @RequestBody PolicyInput request) {
        return service.create(request);
    }

    @GetMapping("/policies/{id}")
    PolicyResponse get(@PathVariable UUID id) {
        return service.get(id);
    }

    @PatchMapping("/policies/{id}")
    PolicyResponse patch(@PathVariable UUID id, @Valid @RequestBody PolicyPatch request) {
        return service.patch(id, request);
    }

    @DeleteMapping("/policies/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable UUID id) {
        service.delete(id);
    }

    @GetMapping("/policies/{id}/versions")
    List<VersionResponse> versions(@PathVariable UUID id) {
        return service.versionList(id);
    }

    @Operation(summary = "Create or replace the draft version's text")
    @PostMapping("/policies/{id}/versions")
    VersionResponse saveDraft(@PathVariable UUID id, @Valid @RequestBody VersionInput request) {
        return service.saveDraft(id, request);
    }

    @Operation(summary = "Line diff of version v against the previous one")
    @GetMapping("/policies/{id}/versions/{v}/diff")
    List<DiffLine> diff(@PathVariable UUID id, @PathVariable int v) {
        return service.diff(id, v);
    }

    @Operation(summary = "Publish a draft. materialChange (default true) resets acknowledgements; the first is always material")
    @PostMapping("/policy-versions/{id}/publish")
    VersionResponse publish(@PathVariable UUID id, @Valid @RequestBody PublishInput request) {
        return service.publish(id, request);
    }

    @Operation(summary = "Policies I still need to acknowledge")
    @GetMapping("/me/policies/pending")
    List<PolicyResponse> pending() {
        return service.myPending();
    }

    @Operation(summary = "I have read and understood this version")
    @PostMapping("/policy-versions/{id}/acknowledge")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void acknowledge(@PathVariable UUID id, HttpServletRequest http) {
        service.acknowledge(id, http.getRemoteAddr());
    }

    @Operation(summary = "Who has and hasn't acknowledged (owner, Admin, HR)")
    @GetMapping("/policy-versions/{id}/acknowledgements")
    AckReport acknowledgements(@PathVariable UUID id) {
        return service.acknowledgements(id);
    }

    @Operation(summary = "Remind everyone who hasn't acknowledged (once a day per person)")
    @PostMapping("/policy-versions/{id}/remind")
    Map<String, Integer> remind(@PathVariable UUID id) {
        return Map.of("reminded", service.remind(id));
    }
}
