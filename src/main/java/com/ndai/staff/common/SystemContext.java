package com.ndai.staff.common;

import com.ndai.staff.security.CurrentUser;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.UUID;

/**
 * Runs job code "inside" one org (AC-10): the tenant filter applies and audit rows have no actor (system).
 * Call @Transactional service methods from inside the runnable so their session picks up the org.
 */
public final class SystemContext {

    private SystemContext() {
    }

    public static void runAs(UUID orgId, Runnable work) {
        runAs(CurrentUser.system(orgId), work);
    }

    public static void runAs(CurrentUser user, Runnable work) {
        SecurityContext previous = SecurityContextHolder.getContext();
        SecurityContext ctx = SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(new UsernamePasswordAuthenticationToken(user, null, List.of()));
        SecurityContextHolder.setContext(ctx);
        try {
            work.run();
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }
}
