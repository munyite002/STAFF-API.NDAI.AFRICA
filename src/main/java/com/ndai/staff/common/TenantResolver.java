package com.ndai.staff.common;

import com.ndai.staff.security.CurrentUser;
import org.hibernate.context.spi.CurrentTenantIdentifierResolver;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.UUID;

/**
 * The org of the signed-in user. Without one (signup, login, scheduled jobs) the session is "root":
 * unfiltered, and inserts must set organization_id themselves.
 */
public class TenantResolver implements CurrentTenantIdentifierResolver<UUID> {

    public static final UUID ROOT = new UUID(0, 0);

    @Override
    public UUID resolveCurrentTenantIdentifier() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof CurrentUser user ? user.orgId() : ROOT;
    }

    @Override
    public boolean validateExistingCurrentSessions() {
        return false;
    }

    @Override
    public boolean isRoot(UUID tenantId) {
        return ROOT.equals(tenantId);
    }
}
