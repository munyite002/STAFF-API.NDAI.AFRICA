package com.ndai.staff.security;

/** Roles are per organization. A user can hold several; permissions are their union (D-12). */
public enum Role {
    ORG_ADMIN, HR, MANAGER, FINANCE, EMPLOYEE,
    /** Recruitment access without pay and statutory data. */
    RECRUITER
}
