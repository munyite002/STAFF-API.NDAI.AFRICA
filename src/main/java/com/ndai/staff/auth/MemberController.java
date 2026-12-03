package com.ndai.staff.auth;

import com.ndai.staff.audit.AuditService;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.auth.AuthRecords.AuthToken;
import com.ndai.staff.auth.AuthRecords.AuthTokenRepo;
import com.ndai.staff.employee.Employee;
import com.ndai.staff.employee.EmployeeRepository;
import com.ndai.staff.employee.EmployeeService;
import com.ndai.staff.security.CurrentUser;
import com.ndai.staff.security.Role;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.ndai.staff.auth.AuthDtos.*;

/** Logins and roles inside the org. Memberships are a global table, so every query filters by org here. */
@Tag(name = "members")
@RestController
@RequestMapping("/api/v1/members")
class MemberController {

    private final MembershipRepository memberships;
    private final UserRepository users;
    private final EmployeeService employees;
    private final PasswordEncoder passwordEncoder;
    private final AuditService audit;
    private final AuthService auth;
    private final AuthTokenRepo authTokens;
    private final EmployeeRepository employeeRepo;

    MemberController(MembershipRepository memberships, UserRepository users, EmployeeService employees,
                     PasswordEncoder passwordEncoder, AuditService audit, AuthService auth,
                     AuthTokenRepo authTokens, EmployeeRepository employeeRepo) {
        this.auth = auth;
        this.authTokens = authTokens;
        this.employeeRepo = employeeRepo;
        this.memberships = memberships;
        this.users = users;
        this.employees = employees;
        this.passwordEncoder = passwordEncoder;
        this.audit = audit;
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('ORG_ADMIN','HR')")
    @Transactional(readOnly = true)
    List<MemberResponse> list() {
        List<Membership> all = memberships.findByOrgIdOrderByCreatedAt(CurrentUser.get().orgId());
        Map<UUID, User> byId = users.findAllById(all.stream().map(Membership::getUserId).toList()).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
        return all.stream().map(m -> of(m, byId.get(m.getUserId()))).toList();
    }

    @Operation(summary = "Give an employee a login (Admin, HR). Email is their work email; share the temporary password with them",
            description = "HR can't grant ORG_ADMIN or HR. EMPLOYEE is always included.")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('ORG_ADMIN','HR')")
    @Transactional
    MemberResponse create(@Valid @RequestBody CreateMemberRequest r) {
        CurrentUser u = CurrentUser.get();
        Set<Role> roles = r.roles() == null ? Set.of() : r.roles();
        if (!u.isAdmin() && (roles.contains(Role.ORG_ADMIN) || roles.contains(Role.HR))) throw ApiException.forbidden();
        Employee e = employees.require(r.employeeId());
        if (memberships.findByOrgIdAndEmployeeId(u.orgId(), e.getId()).isPresent()) {
            throw ApiException.conflict("DUPLICATE", "This employee already has a login");
        }
        User user = users.findByEmailIgnoreCase(e.getWorkEmail())
                .orElseGet(() -> users.save(new User(e.getWorkEmail(), passwordEncoder.encode(r.password()))));
        Membership m = memberships.save(new Membership(user.getId(), u.orgId(), e.getId(), roles));
        audit.record("member.create", "membership", m.getId(), m.roles().toString());
        return of(m, user);
    }

    @Operation(summary = "Invite an employee by email (Admin, HR). The link is valid 7 days and is also returned to share",
            description = "HR can't grant ORG_ADMIN or HR.")
    @PostMapping("/invite")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('ORG_ADMIN','HR')")
    @Transactional
    InviteCreated invite(@Valid @RequestBody InviteRequest r) {
        CurrentUser u = CurrentUser.get();
        Set<Role> roles = r.roles() == null ? Set.of() : r.roles();
        if (!u.isAdmin() && (roles.contains(Role.ORG_ADMIN) || roles.contains(Role.HR))) throw ApiException.forbidden();
        Employee e = employees.require(r.employeeId());
        if (memberships.findByOrgIdAndEmployeeId(u.orgId(), e.getId()).isPresent()) {
            throw ApiException.conflict("DUPLICATE", "This employee already has a login");
        }
        InviteCreated created = auth.createInvite(u.orgId(), e, roles);
        audit.record("member.invite", "employee", e.getId(), roles.toString());
        return created;
    }

    @Operation(summary = "Invites not accepted yet (Admin, HR): the latest invite per employee without a login, newest first",
            description = "Links can't be shown again. To resend, call POST /members/invite for the employee: "
                    + "it cancels the old link and returns a new one.")
    @GetMapping("/invites")
    @PreAuthorize("hasAnyRole('ORG_ADMIN','HR')")
    @Transactional(readOnly = true)
    List<InviteResponse> invites() {
        UUID orgId = CurrentUser.get().orgId();
        Set<UUID> withLogin = memberships.findByOrgIdOrderByCreatedAt(orgId).stream()
                .map(Membership::getEmployeeId).collect(Collectors.toSet());
        Map<UUID, AuthToken> latest = new LinkedHashMap<>();
        for (AuthToken t : authTokens.findByPurposeAndOrgIdOrderByCreatedAtDesc("INVITE", orgId)) {
            if (t.employeeId != null && !withLogin.contains(t.employeeId)) latest.putIfAbsent(t.employeeId, t);
        }
        // Tenant-filtered and skips deleted employees.
        Map<UUID, Employee> people = employeeRepo.findAllById(latest.keySet()).stream()
                .collect(Collectors.toMap(Employee::getId, Function.identity()));
        Instant now = Instant.now();
        return latest.values().stream().filter(t -> people.containsKey(t.employeeId)).map(t -> {
            Employee e = people.get(t.employeeId);
            Set<Role> roles = t.roles == null ? Set.of() : Arrays.stream(t.roles).map(Role::valueOf).collect(Collectors.toSet());
            return new InviteResponse(e.getId(), e.displayName(), e.getWorkEmail(), roles, t.createdAt, t.expiresAt,
                    inviteStatus(t, now));
        }).toList();
    }

    /** Pending while the link still works; otherwise it expired (or was cancelled) and needs a resend. */
    static InviteStatus inviteStatus(AuthToken t, Instant now) {
        return t.usedAt == null && t.expiresAt.isAfter(now) ? InviteStatus.PENDING : InviteStatus.EXPIRED;
    }

    @Operation(summary = "Replace a member's roles (Admin). Not your own")
    @PatchMapping("/{id}/roles")
    @PreAuthorize("hasRole('ORG_ADMIN')")
    @Transactional
    MemberResponse setRoles(@PathVariable UUID id, @Valid @RequestBody RolesRequest r) {
        Membership m = target(id);
        if (!r.roles().contains(Role.ORG_ADMIN)) requireAnotherAdmin(m);
        m.setRoles(r.roles());
        audit.record("member.roles", "membership", id, m.roles().toString());
        return of(m, users.findById(m.getUserId()).orElseThrow());
    }

    @PostMapping("/{id}/deactivate")
    @PreAuthorize("hasRole('ORG_ADMIN')")
    @Transactional
    MemberResponse deactivate(@PathVariable UUID id) {
        Membership m = target(id);
        requireAnotherAdmin(m);
        m.setActive(false);
        audit.record("member.deactivate", "membership", id, null);
        return of(m, users.findById(m.getUserId()).orElseThrow());
    }

    @PostMapping("/{id}/reactivate")
    @PreAuthorize("hasRole('ORG_ADMIN')")
    @Transactional
    MemberResponse reactivate(@PathVariable UUID id) {
        Membership m = target(id);
        m.setActive(true);
        audit.record("member.reactivate", "membership", id, null);
        return of(m, users.findById(m.getUserId()).orElseThrow());
    }

    private Membership target(UUID id) {
        CurrentUser u = CurrentUser.get();
        Membership m = memberships.findByIdAndOrgId(id, u.orgId()).orElseThrow(() -> ApiException.notFound("Member"));
        if (m.getId().equals(u.membershipId())) throw ApiException.selfAction();
        return m;
    }

    /** OR-07: the last active Org Admin can't be demoted or deactivated. */
    private void requireAnotherAdmin(Membership m) {
        if (!m.roles().contains(Role.ORG_ADMIN)) return;
        boolean another = memberships.findByOrgIdOrderByCreatedAt(m.getOrgId()).stream()
                .anyMatch(o -> !o.getId().equals(m.getId()) && o.isActive() && o.roles().contains(Role.ORG_ADMIN));
        if (!another) throw ApiException.conflict("LAST_ORG_ADMIN", "The organization needs at least one Org Admin");
    }

    private static MemberResponse of(Membership m, User user) {
        return new MemberResponse(m.getId(), m.getUserId(), user.getEmail(), m.getEmployeeId(), m.roles(), m.isActive());
    }
}
