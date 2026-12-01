package com.ndai.staff.common;

import jakarta.persistence.Column;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.MappedSuperclass;
import org.hibernate.annotations.TenantId;

import com.ndai.staff.security.CurrentUser;

import java.util.Optional;
import java.util.UUID;

/**
 * Base for every tenant table. Hibernate adds "organization_id = :currentOrg" to every query
 * and stamps it on insert, from {@link TenantResolver}.
 */
@MappedSuperclass
public abstract class TenantEntity {

    @Id
    @GeneratedValue
    private UUID id;

    @TenantId
    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID orgId;

    public UUID getId() {
        return id;
    }

    public UUID getOrgId() {
        return orgId;
    }

    /**
     * For findById results: loading by primary key may bypass the @TenantId filter, so check the org explicitly.
     * Another org's record is reported as not found, so ids can't be probed.
     */
    public static <T extends TenantEntity> T owned(Optional<T> found, String what) {
        UUID org = CurrentUser.get().orgId();
        return found.filter(e -> org.equals(e.getOrgId())).orElseThrow(() -> ApiException.notFound(what));
    }

    /** Only for code running without a signed-in user (signup, jobs), where Hibernate can't stamp it. */
    public void assignOrg(UUID orgId) {
        this.orgId = orgId;
    }
}
