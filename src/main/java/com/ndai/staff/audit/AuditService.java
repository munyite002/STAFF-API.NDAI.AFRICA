package com.ndai.staff.audit;

import com.ndai.staff.security.CurrentUser;
import org.springframework.stereotype.Service;

import java.util.UUID;

/** Call inside the service transaction that makes the change, so both commit or neither does. */
@Service
public class AuditService {

    private final AuditLogRepository repository;

    AuditService(AuditLogRepository repository) {
        this.repository = repository;
    }

    public void record(String action, String resourceType, UUID resourceId, String detail) {
        repository.save(new AuditLog(CurrentUser.get().userId(), action, resourceType, resourceId, detail));
    }

    /** For code that runs before anyone is signed in to an org (login, signup, token refresh). */
    public void recordFor(UUID orgId, UUID actorId, String action, String resourceType, UUID resourceId, String detail) {
        AuditLog log = new AuditLog(actorId, action, resourceType, resourceId, detail);
        log.assignOrg(orgId);
        repository.save(log);
    }
}
