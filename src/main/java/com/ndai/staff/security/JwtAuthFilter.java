package com.ndai.staff.security;

import com.ndai.staff.auth.AuthRecords.ApiKeyRepo;
import com.ndai.staff.auth.AuthRecords.PrivacyAckRepo;
import com.ndai.staff.auth.Membership;
import com.ndai.staff.auth.MembershipRepository;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.RateLimiter;
import com.ndai.staff.org.OrganizationRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/**
 * Authenticates each request:
 * - "Authorization: Bearer <access jwt>": loads the membership from the database, so role changes and deactivation
 * apply at once (AU-04); enforces the privacy notice (AU-11) and the per-user rate limit (AU-13).
 * - "X-Api-Key: nsk_...": a device collector, only for POST /attendance/punches/bulk (OR-08).
 * Anything invalid leaves the request anonymous, so protected routes answer 401.
 */
class JwtAuthFilter extends OncePerRequestFilter {

    private static final String BULK_PUNCHES = "/api/v1/attendance/punches/bulk";
    /** Reachable before the privacy notice is acknowledged. */
    private static final List<String> PRIVACY_EXEMPT = List.of("/api/v1/me", "/api/v1/auth/", "/api/v1/privacy-notices/current",
            "/api/v1/me/privacy-notice/acknowledge");

    private final JwtService jwtService;
    private final MembershipRepository memberships;
    private final ApiKeyRepo apiKeys;
    private final PrivacyAckRepo privacyAcks;
    private final OrganizationRepository orgs;
    private final RateLimiter rateLimiter;

    JwtAuthFilter(JwtService jwtService, MembershipRepository memberships, ApiKeyRepo apiKeys, PrivacyAckRepo privacyAcks,
                  OrganizationRepository orgs, RateLimiter rateLimiter) {
        this.jwtService = jwtService;
        this.memberships = memberships;
        this.apiKeys = apiKeys;
        this.privacyAcks = privacyAcks;
        this.orgs = orgs;
        this.rateLimiter = rateLimiter;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        String apiKey = request.getHeader("X-Api-Key");
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (apiKey != null && path.equals(BULK_PUNCHES) && apiKey.length() > 12) {
            apiKeys.findByPrefix(apiKey.substring(0, 12))
                    .filter(k -> !k.isRevoked() && MessageDigest.isEqual(k.getKeyHash().getBytes(StandardCharsets.UTF_8),
                            sha256(apiKey).getBytes(StandardCharsets.UTF_8)))
                    .ifPresent(k -> {
                        k.touch();
                        apiKeys.save(k);
                        authenticate(new CurrentUser(null, null, k.getOrgId(), null, Set.of(), CurrentUser.Kind.DEVICE), List.of());
                    });
        } else if (header != null && header.startsWith("Bearer ")) {
            var membership = jwtService.verify(header.substring(7), JwtService.ACCESS)
                    .flatMap(claims -> memberships.findById(JwtService.membershipId(claims)))
                    .filter(Membership::isActive);
            if (membership.isPresent()) {
                Membership m = membership.get();
                CurrentUser user = new CurrentUser(m.getUserId(), m.getId(), m.getOrgId(), m.getEmployeeId(), m.roles(), CurrentUser.Kind.USER);
                try {
                    rateLimiter.check("api:" + m.getUserId(), 300, Duration.ofMinutes(1));
                } catch (ApiException e) {
                    problem(response, 429, "RATE_LIMITED", "Too many requests. Try again in a minute");
                    return;
                }
                if (PRIVACY_EXEMPT.stream().noneMatch(p -> path.equals(p) || (p.endsWith("/") && path.startsWith(p)))) {
                    int version = orgs.findById(m.getOrgId()).map(o -> o.getPrivacyNoticeVersion()).orElse(0);
                    if (!privacyAcks.acknowledged(m.getUserId(), m.getOrgId(), version)) {
                        problem(response, 403, "PRIVACY_NOTICE_REQUIRED", "Read and acknowledge the privacy notice first");
                        return;
                    }
                }
                authenticate(user, user.roles().stream().map(r -> new SimpleGrantedAuthority("ROLE_" + r.name())).toList());
            }
        }
        chain.doFilter(request, response);
    }

    private static void authenticate(CurrentUser user, List<SimpleGrantedAuthority> authorities) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null, authorities));
    }

    private static void problem(HttpServletResponse res, int status, String code, String detail) throws IOException {
        res.setStatus(status);
        res.setContentType("application/problem+json");
        res.getWriter().write("{\"type\":\"about:blank\",\"status\":" + status + ",\"code\":\"" + code + "\",\"detail\":\"" + detail + "\"}");
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
