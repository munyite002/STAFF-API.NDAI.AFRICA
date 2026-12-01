package com.ndai.staff.auth;

import com.ndai.staff.audit.AuditService;
import com.ndai.staff.auth.AuthRecords.AuthToken;
import com.ndai.staff.auth.AuthRecords.AuthTokenRepo;
import com.ndai.staff.auth.AuthRecords.PrivacyAck;
import com.ndai.staff.auth.AuthRecords.PrivacyAckRepo;
import com.ndai.staff.auth.AuthRecords.RecoveryCode;
import com.ndai.staff.auth.AuthRecords.RecoveryCodeRepo;
import com.ndai.staff.auth.AuthRecords.RefreshToken;
import com.ndai.staff.auth.AuthRecords.RefreshTokenRepo;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.RateLimiter;
import com.ndai.staff.employee.Employee;
import com.ndai.staff.employee.EmployeeRepository;
import com.ndai.staff.employee.EmployeeStatus;
import com.ndai.staff.inbox.InboxService;
import com.ndai.staff.leave.LeaveTypeSeeder;
import com.ndai.staff.lifecycle.ChecklistService;
import com.ndai.staff.org.Organization;
import com.ndai.staff.org.OrganizationRepository;
import com.ndai.staff.review.ReviewService;
import com.ndai.staff.security.CurrentUser;
import com.ndai.staff.security.JwtService;
import com.ndai.staff.security.Role;
import io.jsonwebtoken.Claims;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.ndai.staff.auth.AuthDtos.*;

@Service
class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int MAX_FAILED = 5;
    private static final Duration LOCK = Duration.ofMinutes(15);
    private static final Duration REUSE_GRACE = Duration.ofSeconds(10);

    /** What the controller needs to finish a sign-in: the body, and the refresh token for the cookie. */
    record Outcome(LoginResponse body, String refreshToken) {
    }

    private final UserRepository users;
    private final MembershipRepository memberships;
    private final OrganizationRepository orgs;
    private final EmployeeRepository employees;
    private final LeaveTypeSeeder leaveTypeSeeder;
    private final ChecklistService checklists;
    private final ReviewService reviewSeeds;
    private final RefreshTokenRepo refreshTokens;
    private final AuthTokenRepo authTokens;
    private final RecoveryCodeRepo recoveryCodes;
    private final PrivacyAckRepo privacyAcks;
    private final InboxService inbox;
    private final AuditService audit;
    private final RateLimiter rateLimiter;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final boolean requireAdmin2fa;
    private final int refreshDays;
    /** Checked when the email is unknown, so both paths cost one BCrypt compare (AU-02). */
    private final String dummyHash;
    /** AU-09: wrong codes per challenge; five end it. */
    private final Map<String, Integer> challengeFailures = new ConcurrentHashMap<>();

    AuthService(UserRepository users, MembershipRepository memberships, OrganizationRepository orgs, EmployeeRepository employees,
                LeaveTypeSeeder leaveTypeSeeder, ChecklistService checklists, ReviewService reviewSeeds,
                RefreshTokenRepo refreshTokens, AuthTokenRepo authTokens, RecoveryCodeRepo recoveryCodes,
                PrivacyAckRepo privacyAcks, InboxService inbox, AuditService audit, RateLimiter rateLimiter,
                PasswordEncoder passwordEncoder, JwtService jwtService,
                @Value("${app.require-admin-2fa}") boolean requireAdmin2fa,
                @Value("${app.refresh-token-days}") int refreshDays) {
        this.users = users;
        this.memberships = memberships;
        this.orgs = orgs;
        this.employees = employees;
        this.leaveTypeSeeder = leaveTypeSeeder;
        this.checklists = checklists;
        this.reviewSeeds = reviewSeeds;
        this.refreshTokens = refreshTokens;
        this.authTokens = authTokens;
        this.recoveryCodes = recoveryCodes;
        this.privacyAcks = privacyAcks;
        this.inbox = inbox;
        this.audit = audit;
        this.rateLimiter = rateLimiter;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.requireAdmin2fa = requireAdmin2fa;
        this.refreshDays = refreshDays;
        this.dummyHash = passwordEncoder.encode("not-a-real-password");
    }

    // ---------- Signup and login ----------

    /** Creates the org, its first Org Admin (user + employee), and the Kenya leave types, checklists and Tech template. */
    @Transactional
    Outcome signup(SignupRequest r, String ip, String userAgent) {
        rateLimiter.check("signup:" + ip, 5, Duration.ofHours(1));
        if (users.findByEmailIgnoreCase(r.email()).isPresent()) {
            throw ApiException.conflict("EMAIL_TAKEN", "That email already has an account. Log in instead.");
        }
        Organization org = orgs.saveAndFlush(new Organization(r.orgName().trim(), r.orgSlug()));
        User user = users.save(new User(r.email(), passwordEncoder.encode(r.password())));
        Employee admin = new Employee(org.nextEmployeeNumber(), r.firstName().trim(), r.lastName().trim(), r.email(),
                LocalDate.now(org.zone()), EmployeeStatus.ACTIVE);
        admin.assignOrg(org.getId());
        employees.save(admin);
        Membership membership = memberships.save(new Membership(user.getId(), org.getId(), admin.getId(), Set.of(Role.ORG_ADMIN)));
        leaveTypeSeeder.seedKenya(org.getId());
        checklists.seedDefaults(org.getId());
        reviewSeeds.seedTech(org.getId());
        sendVerification(user, org.getId());
        audit.recordFor(org.getId(), user.getId(), "org.signup", "organization", org.getId(), org.getSlug());
        return signIn(user, membership, ip, userAgent);
    }

    /** AU-02: five failures lock the account for 15 minutes; unknown emails cost the same and say the same. */
    @Transactional(noRollbackFor = {BadCredentialsException.class, ApiException.class})
    Outcome login(LoginRequest r, String ip, String userAgent) {
        rateLimiter.check("login:" + ip, 10, Duration.ofMinutes(1));
        User user = users.findByEmailIgnoreCase(r.email()).orElse(null);
        if (user != null && user.lockedUntil != null && user.lockedUntil.isAfter(Instant.now())) {
            throw new ApiException(HttpStatus.LOCKED, "ACCOUNT_LOCKED", "Too many failed attempts. Try again in 15 minutes or reset your password");
        }
        boolean ok = passwordEncoder.matches(r.password(), user == null ? dummyHash : user.getPasswordHash());
        if (user == null || !ok) {
            if (user != null) {
                user.failedAttempts++;
                if (user.failedAttempts >= MAX_FAILED) {
                    user.lockedUntil = Instant.now().plus(LOCK);
                    user.failedAttempts = 0;
                }
                memberships.findByUserIdAndActiveTrue(user.getId()).forEach(m ->
                        audit.recordFor(m.getOrgId(), user.getId(), "auth.login_failed", "user", user.getId(), null));
            } else {
                log.info("Failed login for unknown email (hash {})", sha256(r.email().trim().toLowerCase()).substring(0, 12)); // PR-04
            }
            throw new BadCredentialsException("Invalid credentials");
        }
        user.failedAttempts = 0;
        user.lockedUntil = null;

        List<Membership> active = memberships.findByUserIdAndActiveTrue(user.getId());
        Map<UUID, Organization> byId = orgs.findAllById(active.stream().map(Membership::getOrgId).toList()).stream()
                .collect(Collectors.toMap(Organization::getId, Function.identity()));
        Membership chosen;
        if (r.orgSlug() != null && !r.orgSlug().isBlank()) {
            chosen = active.stream().filter(m -> byId.get(m.getOrgId()).getSlug().equals(r.orgSlug())).findFirst()
                    .orElseThrow(() -> new BadCredentialsException("Invalid credentials"));
        } else if (active.size() == 1) {
            chosen = active.getFirst();
        } else if (active.isEmpty()) {
            throw new BadCredentialsException("Invalid credentials");
        } else {
            List<OrgChoice> choices = active.stream().map(m -> byId.get(m.getOrgId())).map(o -> new OrgChoice(o.getSlug(), o.getName())).toList();
            return new Outcome(LoginResponse.orgChoice(choices), null);
        }
        return signIn(user, chosen, ip, userAgent);
    }

    /** AU-08: Org Admin and HR get no session without 2FA; anyone with 2FA on gets a challenge first. */
    private Outcome signIn(User user, Membership m, String ip, String userAgent) {
        if (user.totpEnabled) {
            return new Outcome(LoginResponse.challenge(jwtService.issue(user.getId(), m.getId(), JwtService.CHALLENGE, Duration.ofMinutes(5))), null);
        }
        if (requireAdmin2fa && (m.roles().contains(Role.ORG_ADMIN) || m.roles().contains(Role.HR))) {
            return new Outcome(LoginResponse.setup(jwtService.issue(user.getId(), m.getId(), JwtService.SETUP, Duration.ofMinutes(15))), null);
        }
        return session(user, m, ip, userAgent);
    }

    private Outcome session(User user, Membership m, String ip, String userAgent) {
        String refresh = newRefreshToken(user.getId(), m.getId(), UUID.randomUUID(), ip, userAgent);
        audit.recordFor(m.getOrgId(), user.getId(), "auth.login", "user", user.getId(), null);
        return new Outcome(LoginResponse.session(jwtService.issue(user.getId(), m.getId()), jwtService.ttlSeconds()), refresh);
    }

    // ---------- 2FA ----------

    @Transactional(noRollbackFor = ApiException.class)
    Outcome verifyTwoFactor(TwoFactorVerify r, String ip, String userAgent) {
        Claims c = jwtService.verify(r.challengeToken(), JwtService.CHALLENGE)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "TOKEN_EXPIRED", "Sign in again"));
        String jti = c.getId();
        if (challengeFailures.getOrDefault(jti, 0) >= MAX_FAILED) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "TWO_FACTOR_INVALID", "Too many wrong codes. Sign in again");
        }
        User user = users.findById(UUID.fromString(c.getSubject())).orElseThrow();
        Membership m = memberships.findById(JwtService.membershipId(c)).filter(Membership::isActive)
                .orElseThrow(() -> new BadCredentialsException("Invalid credentials"));
        boolean ok = false;
        if (r.code() != null) {
            long step = Totp.verify(user.totpSecret, r.code(), Instant.now(), user.totpLastStep);
            if (step >= 0) {
                user.totpLastStep = step;
                ok = true;
            }
        } else if (r.recoveryCode() != null) {
            String hash = sha256(r.recoveryCode().trim().toUpperCase());
            for (RecoveryCode rc : recoveryCodes.findByUserIdAndUsedAtIsNull(user.getId())) {
                if (rc.codeHash.equals(hash)) {
                    rc.usedAt = Instant.now();
                    ok = true;
                    audit.recordFor(m.getOrgId(), user.getId(), "auth.recovery_code_used", "user", user.getId(), null);
                    break;
                }
            }
        }
        if (!ok) {
            challengeFailures.merge(jti, 1, Integer::sum);
            throw new ApiException(HttpStatus.UNAUTHORIZED, "TWO_FACTOR_INVALID", "That code isn't right");
        }
        challengeFailures.remove(jti);
        return session(user, m, ip, userAgent);
    }

    /** Signed in, or holding a setup token. Returns the secret and an otpauth:// URI for the authenticator app. */
    @Transactional
    TwoFactorSetup setupTwoFactor(String setupToken) {
        User user = twoFactorUser(setupToken);
        String secret = Totp.newSecret();
        user.totpPendingSecret = secret;
        String label = URLEncoder.encode("Ndai Staff:" + user.getEmail(), StandardCharsets.UTF_8).replace("+", "%20");
        return new TwoFactorSetup(secret, "otpauth://totp/" + label + "?secret=" + secret + "&issuer=Ndai%20Staff&digits=6&period=30");
    }

    /** Confirms a code against the pending secret; returns 10 recovery codes once, and a session for a setup token. */
    @Transactional
    Outcome enableTwoFactor(TwoFactorEnable r, String ip, String userAgent) {
        User user = twoFactorUser(r.setupToken());
        if (user.totpPendingSecret == null) throw ApiException.conflict("INVALID_TRANSITION", "Start 2FA setup first");
        long step = Totp.verify(user.totpPendingSecret, r.code(), Instant.now(), null);
        if (step < 0) throw new ApiException(HttpStatus.UNAUTHORIZED, "TWO_FACTOR_INVALID", "That code isn't right");
        user.totpSecret = user.totpPendingSecret;
        user.totpPendingSecret = null;
        user.totpEnabled = true;
        user.totpLastStep = step;
        recoveryCodes.deleteByUserId(user.getId());
        recoveryCodes.flush();
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            String code = Totp.newSecret().substring(0, 10);
            codes.add(code);
            RecoveryCode rc = new RecoveryCode();
            rc.userId = user.getId();
            rc.codeHash = sha256(code);
            recoveryCodes.save(rc);
        }
        Membership m = setupMembership(r.setupToken());
        audit.recordFor(m.getOrgId(), user.getId(), "auth.2fa_enabled", "user", user.getId(), null);
        if (r.setupToken() != null) {
            Outcome s = session(user, m, ip, userAgent);
            return new Outcome(s.body().withRecoveryCodes(codes), s.refreshToken());
        }
        return new Outcome(LoginResponse.recovery(codes), null);
    }

    /** Needs the password and a code. Refused while you hold a role that requires 2FA. */
    @Transactional
    void disableTwoFactor(TwoFactorDisable r) {
        CurrentUser u = CurrentUser.get();
        User user = users.findById(u.userId()).orElseThrow();
        boolean privileged = memberships.findByUserIdAndActiveTrue(user.getId()).stream()
                .anyMatch(m -> m.roles().contains(Role.ORG_ADMIN) || m.roles().contains(Role.HR));
        if (requireAdmin2fa && privileged) throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Org Admin and HR must keep 2FA on");
        if (!passwordEncoder.matches(r.password(), user.getPasswordHash())) throw new BadCredentialsException("Invalid credentials");
        if (Totp.verify(user.totpSecret, r.code(), Instant.now(), user.totpLastStep) < 0) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "TWO_FACTOR_INVALID", "That code isn't right");
        }
        user.totpEnabled = false;
        user.totpSecret = null;
        recoveryCodes.deleteByUserId(user.getId());
        audit.record("auth.2fa_disabled", "user", user.getId(), null);
    }

    private User twoFactorUser(String setupToken) {
        if (setupToken != null) {
            Claims c = jwtService.verify(setupToken, JwtService.SETUP)
                    .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "TOKEN_EXPIRED", "Sign in again"));
            return users.findById(UUID.fromString(c.getSubject())).orElseThrow();
        }
        return users.findById(CurrentUser.get().userId()).orElseThrow();
    }

    private Membership setupMembership(String setupToken) {
        if (setupToken != null) {
            Claims c = jwtService.verify(setupToken, JwtService.SETUP).orElseThrow();
            return memberships.findById(JwtService.membershipId(c)).orElseThrow();
        }
        return memberships.findById(CurrentUser.get().membershipId()).orElseThrow();
    }

    // ---------- Refresh, logout, sessions ----------

    /**
     * AU-06: rotates. Reusing a rotated token revokes the whole family (and is audited), except within 10 seconds
     * of the rotation, which is two tabs refreshing at once: that gets a fresh access token without rotating again.
     */
    @Transactional(noRollbackFor = ApiException.class)
    Outcome refresh(String token, String ip, String userAgent) {
        if (token == null) throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Sign in first");
        RefreshToken rt = refreshTokens.findByTokenHash(sha256(token))
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Sign in first"));
        Membership m = memberships.findById(rt.membershipId).filter(Membership::isActive)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Sign in first"));
        if (rt.revokedAt != null || rt.expiresAt.isBefore(Instant.now())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Sign in again");
        }
        if (rt.replacedAt != null) {
            if (rt.replacedAt.plus(REUSE_GRACE).isAfter(Instant.now())) {
                return new Outcome(LoginResponse.session(jwtService.issue(rt.userId, m.getId()), jwtService.ttlSeconds()), null);
            }
            revokeFamily(rt.familyId);
            audit.recordFor(m.getOrgId(), rt.userId, "auth.refresh_reused", "user", rt.userId, "family revoked");
            throw new ApiException(HttpStatus.UNAUTHORIZED, "REFRESH_REUSED", "This session was ended for safety. Sign in again");
        }
        rt.replacedAt = Instant.now();
        String next = newRefreshToken(rt.userId, m.getId(), rt.familyId, ip, userAgent);
        return new Outcome(LoginResponse.session(jwtService.issue(rt.userId, m.getId()), jwtService.ttlSeconds()), next);
    }

    @Transactional
    void logout(String token) {
        if (token == null) return;
        refreshTokens.findByTokenHash(sha256(token)).ifPresent(rt -> revokeFamily(rt.familyId));
    }

    @Transactional(readOnly = true)
    List<SessionResponse> sessions(String currentToken) {
        UUID me = CurrentUser.get().userId();
        String currentHash = currentToken == null ? null : sha256(currentToken);
        Map<UUID, List<RefreshToken>> families = refreshTokens.findByUserId(me).stream()
                .collect(Collectors.groupingBy(rt -> rt.familyId));
        List<SessionResponse> out = new ArrayList<>();
        for (var e : families.entrySet()) {
            RefreshToken live = e.getValue().stream().filter(rt -> rt.revokedAt == null && rt.replacedAt == null
                    && rt.expiresAt.isAfter(Instant.now())).findFirst().orElse(null);
            if (live == null) continue;
            Instant started = e.getValue().stream().map(rt -> rt.createdAt).min(Instant::compareTo).orElse(live.createdAt);
            out.add(new SessionResponse(e.getKey(), started, live.createdAt, live.userAgent, live.ip, live.tokenHash.equals(currentHash)));
        }
        return out;
    }

    @Transactional
    void endSession(UUID familyId) {
        UUID me = CurrentUser.get().userId();
        List<RefreshToken> family = refreshTokens.findByFamilyId(familyId);
        if (family.isEmpty() || !family.getFirst().userId.equals(me)) throw ApiException.notFound("Session");
        revokeFamily(familyId);
    }

    /** Ends every session of a user (password reset). */
    @Transactional
    void revokeAll(UUID userId) {
        refreshTokens.findByUserId(userId).forEach(rt -> {
            if (rt.revokedAt == null) rt.revokedAt = Instant.now();
        });
    }

    private void revokeFamily(UUID familyId) {
        refreshTokens.findByFamilyId(familyId).forEach(rt -> {
            if (rt.revokedAt == null) rt.revokedAt = Instant.now();
        });
    }

    private String newRefreshToken(UUID userId, UUID membershipId, UUID familyId, String ip, String userAgent) {
        String token = randomToken();
        RefreshToken rt = new RefreshToken();
        rt.userId = userId;
        rt.membershipId = membershipId;
        rt.familyId = familyId;
        rt.tokenHash = sha256(token);
        rt.expiresAt = Instant.now().plus(Duration.ofDays(refreshDays));
        rt.ip = ip;
        rt.userAgent = userAgent == null ? null : userAgent.substring(0, Math.min(255, userAgent.length()));
        refreshTokens.save(rt);
        return token;
    }

    // ---------- Org switching ----------

    @Transactional
    Outcome switchOrg(String orgSlug, String ip, String userAgent) {
        CurrentUser u = CurrentUser.get();
        User user = users.findById(u.userId()).orElseThrow();
        Organization org = orgs.findBySlug(orgSlug).orElseThrow(() -> ApiException.notFound("Organization"));
        Membership m = memberships.findByOrgIdAndUserId(org.getId(), user.getId()).filter(Membership::isActive)
                .orElseThrow(() -> ApiException.notFound("Organization"));
        return signIn(user, m, ip, userAgent); // re-checks 2FA for the target roles
    }

    // ---------- Invites, reset, verification ----------

    /** Public: what the accept-invite screen shows. */
    @Transactional(readOnly = true)
    InviteInfo invite(String token) {
        AuthToken t = usable(token, "INVITE");
        Organization org = orgs.findById(t.orgId).orElseThrow();
        Employee e = employees.findById(t.employeeId).orElseThrow();
        return new InviteInfo(org.getName(), e.getWorkEmail(), e.displayName(), users.findByEmailIgnoreCase(e.getWorkEmail()).isPresent());
    }

    /** Set a password (or confirm an existing account's) and join the org. */
    @Transactional
    Outcome acceptInvite(AcceptInvite r, String ip, String userAgent) {
        AuthToken t = usable(r.token(), "INVITE");
        Employee e = employees.findById(t.employeeId).orElseThrow();
        User user = users.findByEmailIgnoreCase(e.getWorkEmail()).orElse(null);
        if (user == null) {
            user = users.save(new User(e.getWorkEmail(), passwordEncoder.encode(r.password())));
            user.emailVerifiedAt = Instant.now(); // the invite link proves the address
        } else if (!passwordEncoder.matches(r.password(), user.getPasswordHash())) {
            throw new BadCredentialsException("Invalid credentials");
        }
        if (memberships.findByOrgIdAndEmployeeId(t.orgId, e.getId()).isPresent()) {
            throw ApiException.conflict("DUPLICATE", "This invite has already been used");
        }
        Set<Role> roles = t.roles == null ? Set.of() : java.util.Arrays.stream(t.roles).map(Role::valueOf).collect(Collectors.toSet());
        Membership m = memberships.save(new Membership(user.getId(), t.orgId, e.getId(), roles));
        t.usedAt = Instant.now();
        audit.recordFor(t.orgId, user.getId(), "member.accept_invite", "membership", m.getId(), null);
        return signIn(user, m, ip, userAgent);
    }

    /** Always 202, whether or not the account exists. 5 an hour per email. */
    @Transactional
    void forgotPassword(String email) {
        String key = email.trim().toLowerCase();
        try {
            rateLimiter.check("forgot:" + key, 5, Duration.ofHours(1));
        } catch (ApiException e) {
            return; // stay silent: the response must not reveal anything
        }
        users.findByEmailIgnoreCase(key).ifPresent(user -> {
            UUID orgId = memberships.findByUserIdAndActiveTrue(user.getId()).stream().map(Membership::getOrgId).findFirst().orElse(null);
            if (orgId == null) return;
            String token = token("RESET", user.getId(), orgId, null, null, Duration.ofMinutes(30));
            inbox.emailTo(orgId, user.getEmail(), "Reset your password",
                    "Someone asked to reset your Ndai Staff password. If it was you, open this link within 30 minutes:\n\n"
                            + inbox.frontendUrl() + "/reset-password?token=" + token + "\n\nIf it wasn't you, ignore this email.");
        });
    }

    /** Sets the new password and ends every session (AU-10). */
    @Transactional
    void resetPassword(ResetPassword r) {
        AuthToken t = usable(r.token(), "RESET");
        User user = users.findById(t.userId).orElseThrow();
        user.setPasswordHash(passwordEncoder.encode(r.password()));
        user.failedAttempts = 0;
        user.lockedUntil = null;
        t.usedAt = Instant.now();
        revokeAll(user.getId());
        audit.recordFor(t.orgId, user.getId(), "auth.password_reset", "user", user.getId(), null);
    }

    @Transactional
    void verifyEmail(String token) {
        AuthToken t = usable(token, "VERIFY");
        User user = users.findById(t.userId).orElseThrow();
        user.emailVerifiedAt = Instant.now();
        t.usedAt = Instant.now();
    }

    @Transactional
    void changePassword(ChangePasswordRequest r) {
        User user = users.findById(CurrentUser.get().userId()).orElseThrow();
        if (!passwordEncoder.matches(r.currentPassword(), user.getPasswordHash())) {
            throw new BadCredentialsException("Invalid credentials");
        }
        user.setPasswordHash(passwordEncoder.encode(r.newPassword()));
        audit.record("auth.password_change", "user", user.getId(), null);
    }

    /** Creates an invite for an employee and emails it. Also returned, so HR can share it another way. */
    @Transactional
    InviteCreated createInvite(UUID orgId, Employee e, Set<Role> roles) {
        authTokens.findByPurposeAndEmployeeIdAndUsedAtIsNull("INVITE", e.getId()).forEach(old -> old.usedAt = Instant.now());
        Duration ttl = Duration.ofDays(7);
        String token = token("INVITE", null, orgId, e.getId(), roles, ttl);
        String url = inbox.frontendUrl() + "/accept-invite?token=" + token;
        Organization org = orgs.require(orgId);
        inbox.emailTo(orgId, e.getWorkEmail(), "You're invited to " + org.getName() + " on Ndai Staff",
                "Hello " + e.getFirstName() + ",\n\n" + org.getName() + " has invited you to the staff portal. Set your password here (valid for 7 days):\n\n" + url + "\n");
        return new InviteCreated(e.getId(), e.getWorkEmail(), url, Instant.now().plus(ttl));
    }

    private void sendVerification(User user, UUID orgId) {
        String token = token("VERIFY", user.getId(), orgId, null, null, Duration.ofDays(3));
        inbox.emailTo(orgId, user.getEmail(), "Confirm your email",
                "Confirm your email address for Ndai Staff:\n\n" + inbox.frontendUrl() + "/verify-email?token=" + token + "\n");
    }

    private String token(String purpose, UUID userId, UUID orgId, UUID employeeId, Set<Role> roles, Duration ttl) {
        String token = randomToken();
        AuthToken t = new AuthToken();
        t.purpose = purpose;
        t.tokenHash = sha256(token);
        t.userId = userId;
        t.orgId = orgId;
        t.employeeId = employeeId;
        t.roles = roles == null ? null : roles.stream().map(Role::name).toArray(String[]::new);
        t.expiresAt = Instant.now().plus(ttl);
        authTokens.save(t);
        return token;
    }

    private AuthToken usable(String token, String purpose) {
        return authTokens.findByTokenHash(sha256(token == null ? "" : token)).filter(t -> purpose.equals(t.purpose) && t.usable())
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "TOKEN_EXPIRED", "This link is invalid or has expired"));
    }

    // ---------- Me and privacy ----------

    @Transactional(readOnly = true)
    MeResponse me() {
        CurrentUser u = CurrentUser.get();
        User user = users.findById(u.userId()).orElseThrow();
        Organization org = orgs.require(u.orgId());
        Employee e = u.employeeId() == null ? null : employees.findInOrg(u.employeeId()).orElse(null);
        boolean privacy = privacyAcks.acknowledged(user.getId(), org.getId(), org.getPrivacyNoticeVersion());
        return new MeResponse(user.getId(), user.getEmail(), u.roles(),
                new OrgSummary(org.getId(), org.getName(), org.getSlug(), org.getTimezone(), org.getCurrency()),
                e == null ? null : new EmployeeSummary(e.getId(), e.getEmployeeNumber(), e.displayName(),
                        e.getDepartmentId(), e.getManagerId(), e.getStatus()),
                org.today(), user.isTotpEnabled(), user.emailVerifiedAt != null,
                new PrivacyState(org.getPrivacyNoticeVersion(), privacy));
    }

    @Transactional(readOnly = true)
    PrivacyNotice privacyNotice() {
        CurrentUser u = CurrentUser.get();
        Organization org = orgs.require(u.orgId());
        return new PrivacyNotice(org.getPrivacyNoticeVersion(), org.getPrivacyNoticeText(), org.getHostingRegion(),
                privacyAcks.acknowledged(u.userId(), org.getId(), org.getPrivacyNoticeVersion()));
    }

    @Transactional
    void acknowledgePrivacy(int version, String ip) {
        CurrentUser u = CurrentUser.get();
        Organization org = orgs.require(u.orgId());
        if (version != org.getPrivacyNoticeVersion()) throw ApiException.conflict("STALE_VERSION", "Read the current privacy notice first");
        if (!privacyAcks.acknowledged(u.userId(), org.getId(), version)) {
            PrivacyAck a = new PrivacyAck();
            a.userId = u.userId();
            a.orgId = org.getId();
            a.version = version;
            a.ip = ip;
            privacyAcks.save(a);
            audit.record("privacy.acknowledge", "user", u.userId(), "v" + version);
        }
    }

    static String randomToken() {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
