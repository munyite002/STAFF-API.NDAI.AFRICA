package com.ndai.staff.auth;

import com.ndai.staff.employee.EmployeeRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Set;
import java.util.UUID;

/** For other modules (careers): send the staff portal invite to an employee who has no login yet. */
@Component
public class Invites {

    private final AuthService auth;
    private final MembershipRepository memberships;
    private final EmployeeRepository employees;

    Invites(AuthService auth, MembershipRepository memberships, EmployeeRepository employees) {
        this.auth = auth;
        this.memberships = memberships;
        this.employees = employees;
    }

    /** False when the employee already has a login or no longer exists. Runs in the caller's org. */
    @Transactional
    public boolean sendIfNoLogin(UUID orgId, UUID employeeId) {
        if (memberships.findByOrgIdAndEmployeeId(orgId, employeeId).isPresent()) return false;
        return employees.findInOrg(employeeId).map(e -> {
            auth.createInvite(orgId, e, Set.of());
            return true;
        }).orElse(false);
    }
}
