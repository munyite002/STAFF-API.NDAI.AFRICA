package com.ndai.staff.auth;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ndai.staff.employee.EmployeeStatus;
import com.ndai.staff.security.Role;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

final class AuthDtos {

    private AuthDtos() {
    }

    record SignupRequest(@NotBlank @Size(min = 2, max = 160) String orgName,
                         @NotBlank @Pattern(regexp = "^[a-z0-9-]{2,60}$", message = "lowercase letters, digits and dashes")
                         String orgSlug,
                         @NotBlank @Size(max = 80) String firstName,
                         @NotBlank @Size(max = 80) String lastName,
                         @NotBlank @Email @Size(max = 255) String email,
                         @NotBlank @Size(min = 10, max = 128) String password) {
    }

    record LoginRequest(@NotBlank @Email String email, @NotBlank String password,
                        /** Only needed when the account belongs to several organizations. */ String orgSlug) {
    }

    record OrgChoice(String slug, String name) {
    }

    /**
     * One of: a session (accessToken; the refresh token is set as an httpOnly cookie), a 2FA challenge
     * (challengeToken: POST /auth/2fa/verify), a required 2FA setup (setupToken: /auth/2fa/setup then /enable),
     * or a choice of organizations (orgs: log in again with orgSlug).
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record LoginResponse(String accessToken, String tokenType, Long expiresIn, List<OrgChoice> orgs,
                         Boolean twoFactorRequired, String challengeToken, Boolean twoFactorSetupRequired,
                         String setupToken, List<String> recoveryCodes) {

        static LoginResponse session(String token, long ttl) {
            return new LoginResponse(token, "Bearer", ttl, null, null, null, null, null, null);
        }

        static LoginResponse orgChoice(List<OrgChoice> orgs) {
            return new LoginResponse(null, null, null, orgs, null, null, null, null, null);
        }

        static LoginResponse challenge(String token) {
            return new LoginResponse(null, null, null, null, true, token, null, null, null);
        }

        static LoginResponse setup(String token) {
            return new LoginResponse(null, null, null, null, null, null, true, token, null);
        }

        static LoginResponse recovery(List<String> codes) {
            return new LoginResponse(null, null, null, null, null, null, null, null, codes);
        }

        LoginResponse withRecoveryCodes(List<String> codes) {
            return new LoginResponse(accessToken, tokenType, expiresIn, orgs, twoFactorRequired, challengeToken,
                    twoFactorSetupRequired, setupToken, codes);
        }
    }

    record TwoFactorVerify(@NotBlank String challengeToken, String code, String recoveryCode) {
    }

    record SetupTokenInput(String setupToken) {
    }

    record TwoFactorSetup(String secret, String otpauthUri) {
    }

    record TwoFactorEnable(String setupToken, @NotBlank @Pattern(regexp = "^\\d{6}$") String code) {
    }

    record TwoFactorDisable(@NotBlank String password, @NotBlank String code) {
    }

    record SessionResponse(UUID id, Instant startedAt, Instant lastRefreshAt, String userAgent, String ip, boolean current) {
    }

    record SwitchOrgRequest(@NotBlank String orgSlug) {
    }

    record ChangePasswordRequest(@NotBlank String currentPassword, @NotBlank @Size(min = 10, max = 128) String newPassword) {
    }

    record ForgotPasswordRequest(@NotBlank @Email String email) {
    }

    record ResetPassword(@NotBlank String token, @NotBlank @Size(min = 10, max = 128) String password) {
    }

    record TokenInput(@NotBlank String token) {
    }

    record InviteInfo(String orgName, String email, String name, boolean hasAccount) {
    }

    record AcceptInvite(@NotBlank String token, @NotBlank @Size(min = 10, max = 128) String password) {
    }

    record InviteRequest(@NotNull UUID employeeId, Set<Role> roles) {
    }

    record InviteCreated(UUID employeeId, String email, String inviteUrl, Instant expiresAt) {
    }

    enum InviteStatus { PENDING, EXPIRED }

    /** The latest invite of an employee who has no login yet. The link itself can't be shown again: resend instead. */
    record InviteResponse(UUID employeeId, String name, String email, Set<Role> roles, Instant sentAt, Instant expiresAt,
                          InviteStatus status) {
    }

    record OrgSummary(UUID id, String name, String slug, String timezone, String currency) {
    }

    record EmployeeSummary(UUID id, String employeeNumber, String name, UUID departmentId, UUID managerId,
                           EmployeeStatus status) {
    }

    record PrivacyState(int version, boolean acknowledged) {
    }

    /** today is the org's local date: use it instead of the browser clock. */
    record MeResponse(UUID userId, String email, Set<Role> roles, OrgSummary org, EmployeeSummary employee, LocalDate today,
                      boolean twoFactorEnabled, boolean emailVerified, PrivacyState privacyNotice) {
    }

    record PrivacyNotice(int version, String text, String hostingRegion, boolean acknowledged) {
    }

    record PrivacyAckRequest(int version) {
    }

    // ---------- Members ----------

    record CreateMemberRequest(@NotNull UUID employeeId,
                               /** Temporary password; ignored if the email already has an account. */
                               @NotBlank @Size(min = 10, max = 128) String password,
                               Set<Role> roles) {
    }

    record RolesRequest(@NotEmpty Set<Role> roles) {
    }

    record MemberResponse(UUID id, UUID userId, String email, UUID employeeId, Set<Role> roles, boolean active) {
    }
}
