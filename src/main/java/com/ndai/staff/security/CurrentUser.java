package com.ndai.staff.security;

import com.ndai.staff.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Set;
import java.util.UUID;

/**
 * Who is calling: a signed-in member (USER), a device collector with an API key (DEVICE), or a job (SYSTEM).
 * Roles come from the database on every request, not from the token.
 */
public record CurrentUser(UUID userId, UUID membershipId, UUID orgId, UUID employeeId, Set<Role> roles, Kind kind) {

    public enum Kind { USER, DEVICE, SYSTEM }

    public static CurrentUser system(UUID orgId) {
        return new CurrentUser(null, null, orgId, null, Set.of(), Kind.SYSTEM);
    }

    public static CurrentUser get() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof CurrentUser user) {
            return user;
        }
        throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Sign in first");
    }

    public boolean has(Role role) {
        return roles.contains(role);
    }

    public boolean isAdmin() {
        return has(Role.ORG_ADMIN);
    }

    /** HR or Org Admin: org-wide people access. */
    public boolean isHr() {
        return has(Role.HR) || has(Role.ORG_ADMIN);
    }

    public boolean isSelf(UUID employeeId) {
        return employeeId != null && employeeId.equals(this.employeeId);
    }

    /** Employee record of the caller; a member without one can't use self-service endpoints. */
    public UUID requireEmployeeId() {
        if (employeeId == null) {
            throw ApiException.notFound("Your employee record");
        }
        return employeeId;
    }
}
