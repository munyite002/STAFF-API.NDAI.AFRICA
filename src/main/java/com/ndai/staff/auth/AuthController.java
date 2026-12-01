package com.ndai.staff.auth;

import com.ndai.staff.common.ApiException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static com.ndai.staff.auth.AuthDtos.*;

@Tag(name = "auth")
@RestController
@RequestMapping("/api/v1")
class AuthController {

    static final String REFRESH_COOKIE = "ndai_refresh";
    private static final String CSRF_HEADER = "X-CSRF";

    private final AuthService service;
    private final boolean secureCookies;
    private final int refreshDays;
    private final List<String> allowedOrigins;

    AuthController(AuthService service, @Value("${app.secure-cookies}") boolean secureCookies,
                   @Value("${app.refresh-token-days}") int refreshDays, @Value("${app.cors-origins}") String origins) {
        this.service = service;
        this.secureCookies = secureCookies;
        this.refreshDays = refreshDays;
        this.allowedOrigins = Arrays.stream(origins.split(",")).map(String::trim).toList();
    }

    @Operation(summary = "Create an organization and its first Org Admin. Org Admins must then set up 2FA (setupToken)")
    @SecurityRequirements
    @PostMapping("/auth/signup")
    @ResponseStatus(HttpStatus.CREATED)
    LoginResponse signup(@Valid @RequestBody SignupRequest request, HttpServletRequest http, HttpServletResponse res) {
        return finish(service.signup(request, http.getRemoteAddr(), http.getHeader(HttpHeaders.USER_AGENT)), res);
    }

    @Operation(summary = "Log in. Returns a session, a 2FA challenge, a required 2FA setup, or a list of orgs to choose from",
            description = "A session sets an httpOnly refresh cookie on /api/v1/auth. 5 failures lock the account for 15 minutes.")
    @SecurityRequirements
    @PostMapping("/auth/login")
    LoginResponse login(@Valid @RequestBody LoginRequest request, HttpServletRequest http, HttpServletResponse res) {
        return finish(service.login(request, http.getRemoteAddr(), http.getHeader(HttpHeaders.USER_AGENT)), res);
    }

    @Operation(summary = "Second step: the 6-digit code from the authenticator app, or a recovery code")
    @SecurityRequirements
    @PostMapping("/auth/2fa/verify")
    LoginResponse verify(@Valid @RequestBody TwoFactorVerify request, HttpServletRequest http, HttpServletResponse res) {
        return finish(service.verifyTwoFactor(request, http.getRemoteAddr(), http.getHeader(HttpHeaders.USER_AGENT)), res);
    }

    @Operation(summary = "Start 2FA setup (signed in, or with the setupToken from login). Returns the secret and otpauth URI")
    @SecurityRequirements
    @PostMapping("/auth/2fa/setup")
    TwoFactorSetup setup(@RequestBody(required = false) SetupTokenInput request) {
        return service.setupTwoFactor(request == null ? null : request.setupToken());
    }

    @Operation(summary = "Confirm a code to turn 2FA on. Returns 10 recovery codes, once (and a session when using a setupToken)")
    @SecurityRequirements
    @PostMapping("/auth/2fa/enable")
    LoginResponse enable(@Valid @RequestBody TwoFactorEnable request, HttpServletRequest http, HttpServletResponse res) {
        return finish(service.enableTwoFactor(request, http.getRemoteAddr(), http.getHeader(HttpHeaders.USER_AGENT)), res);
    }

    @Operation(summary = "Turn 2FA off (needs password and a code). Not allowed for Org Admin and HR")
    @PostMapping("/auth/2fa/disable")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void disable(@Valid @RequestBody TwoFactorDisable request) {
        service.disableTwoFactor(request);
    }

    @Operation(summary = "New access token from the refresh cookie (rotates it). Send header X-CSRF: 1")
    @SecurityRequirements
    @PostMapping("/auth/refresh")
    LoginResponse refresh(HttpServletRequest http, HttpServletResponse res) {
        requireCsrf(http);
        return finish(service.refresh(cookie(http), http.getRemoteAddr(), http.getHeader(HttpHeaders.USER_AGENT)), res);
    }

    @Operation(summary = "Sign out: ends this session's refresh token family. Send header X-CSRF: 1")
    @SecurityRequirements
    @PostMapping("/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(HttpServletRequest http, HttpServletResponse res) {
        requireCsrf(http);
        service.logout(cookie(http));
        res.addHeader(HttpHeaders.SET_COOKIE, refreshCookie("", Duration.ZERO).toString());
    }

    @Operation(summary = "Always 202. Emails a reset link valid for 30 minutes if the account exists")
    @SecurityRequirements
    @PostMapping("/auth/forgot-password")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void forgot(@Valid @RequestBody ForgotPasswordRequest request) {
        service.forgotPassword(request.email());
    }

    @Operation(summary = "Set a new password with the emailed token. Ends every session")
    @SecurityRequirements
    @PostMapping("/auth/reset-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void reset(@Valid @RequestBody ResetPassword request) {
        service.resetPassword(request);
    }

    @SecurityRequirements
    @PostMapping("/auth/verify-email")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void verifyEmail(@Valid @RequestBody TokenInput request) {
        service.verifyEmail(request.token());
    }

    @Operation(summary = "What the accept-invite screen shows")
    @SecurityRequirements
    @GetMapping("/auth/invites/{token}")
    InviteInfo invite(@PathVariable String token) {
        return service.invite(token);
    }

    @Operation(summary = "Accept an invite: set a password (or enter your existing one) and join")
    @SecurityRequirements
    @PostMapping("/auth/accept-invite")
    LoginResponse acceptInvite(@Valid @RequestBody AcceptInvite request, HttpServletRequest http, HttpServletResponse res) {
        return finish(service.acceptInvite(request, http.getRemoteAddr(), http.getHeader(HttpHeaders.USER_AGENT)), res);
    }

    @PostMapping("/auth/change-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void changePassword(@Valid @RequestBody ChangePasswordRequest request) {
        service.changePassword(request);
    }

    @Operation(summary = "Who am I: user, roles, org, my employee record, the org's today, 2FA and privacy state")
    @GetMapping("/me")
    MeResponse me() {
        return service.me();
    }

    @Operation(summary = "Switch to another org I belong to. 2FA rules for the new roles apply")
    @PostMapping("/me/switch-org")
    LoginResponse switchOrg(@Valid @RequestBody SwitchOrgRequest request, HttpServletRequest http, HttpServletResponse res) {
        return finish(service.switchOrg(request.orgSlug(), http.getRemoteAddr(), http.getHeader(HttpHeaders.USER_AGENT)), res);
    }

    @GetMapping("/me/sessions")
    List<SessionResponse> sessions(HttpServletRequest http) {
        return service.sessions(cookie(http));
    }

    @DeleteMapping("/me/sessions/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void endSession(@PathVariable UUID id) {
        service.endSession(id);
    }

    @Operation(summary = "The org's current privacy notice")
    @GetMapping("/privacy-notices/current")
    PrivacyNotice privacyNotice() {
        return service.privacyNotice();
    }

    @Operation(summary = "Acknowledge the privacy notice. Until then, most endpoints return PRIVACY_NOTICE_REQUIRED")
    @PostMapping("/me/privacy-notice/acknowledge")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void acknowledgePrivacy(@RequestBody PrivacyAckRequest request, HttpServletRequest http) {
        service.acknowledgePrivacy(request.version(), http.getRemoteAddr());
    }

    private LoginResponse finish(AuthService.Outcome outcome, HttpServletResponse res) {
        if (outcome.refreshToken() != null) {
            res.addHeader(HttpHeaders.SET_COOKIE, refreshCookie(outcome.refreshToken(), Duration.ofDays(refreshDays)).toString());
        }
        return outcome.body();
    }

    /** AU-05: httpOnly, Secure, SameSite=Lax, only sent to /api/v1/auth. */
    private ResponseCookie refreshCookie(String value, Duration maxAge) {
        return ResponseCookie.from(REFRESH_COOKIE, value).httpOnly(true).secure(secureCookies).sameSite("Lax")
                .path("/api/v1/auth").maxAge(maxAge).build();
    }

    private static String cookie(HttpServletRequest http) {
        if (http.getCookies() == null) return null;
        return Arrays.stream(http.getCookies()).filter(c -> REFRESH_COOKIE.equals(c.getName())).map(Cookie::getValue)
                .filter(v -> !v.isBlank()).findFirst().orElse(null);
    }

    /** AU-07: a custom header (forces a CORS preflight) and, when the browser sends one, an allowed Origin. */
    private void requireCsrf(HttpServletRequest http) {
        String origin = http.getHeader(HttpHeaders.ORIGIN);
        if (!"1".equals(http.getHeader(CSRF_HEADER)) || (origin != null && !allowedOrigins.contains(origin)
                && !origin.equals(http.getScheme() + "://" + http.getHeader(HttpHeaders.HOST)))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Missing CSRF header");
        }
    }
}
