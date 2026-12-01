package com.ndai.staff.audit;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PagedModel;
import org.springframework.data.web.PageableDefault;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

@Tag(name = "audit")
@RestController
@RequestMapping("/api/v1/audit-logs")
class AuditController {

    record AuditLogResponse(UUID id, UUID actorId, String action, String resourceType, UUID resourceId, String detail,
                            Instant createdAt) {
        static AuditLogResponse of(AuditLog a) {
            return new AuditLogResponse(a.getId(), a.getActorId(), a.getAction(), a.getResourceType(), a.getResourceId(),
                    a.getDetail(), a.getCreatedAt());
        }
    }

    private final AuditLogRepository repository;

    AuditController(AuditLogRepository repository) {
        this.repository = repository;
    }

    @Operation(summary = "Audit trail, newest first (Admin, HR)")
    @GetMapping
    @PreAuthorize("hasAnyRole('ORG_ADMIN','HR')")
    @Transactional(readOnly = true)
    PagedModel<AuditLogResponse> list(@RequestParam(required = false) String resourceType,
                                      @RequestParam(required = false) UUID resourceId,
                                      @RequestParam(required = false) UUID actorId,
                                      @PageableDefault(sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        var page = resourceType != null && resourceId != null
                ? repository.findByResourceTypeAndResourceId(resourceType, resourceId, pageable)
                : resourceType != null ? repository.findByResourceType(resourceType, pageable)
                : actorId != null ? repository.findByActorId(actorId, pageable)
                : repository.findAll(pageable);
        return new PagedModel<>(page.map(AuditLogResponse::of));
    }
}
