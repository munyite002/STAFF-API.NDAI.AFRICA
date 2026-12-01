package com.ndai.staff.employee;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/** PE-04: the only allowed status transitions. */
public enum EmployeeStatus {
    ONBOARDING, PROBATION, ACTIVE, ON_NOTICE, SUSPENDED, EXITED;

    // SPEC-ASSUMPTION: no contracts yet, so the "fixed-term past its end date: ACTIVE to EXITED" exception isn't here.
    private static final Map<EmployeeStatus, Set<EmployeeStatus>> ALLOWED = Map.of(
            ONBOARDING, EnumSet.of(PROBATION, ACTIVE),
            PROBATION, EnumSet.of(ACTIVE, PROBATION, EXITED),
            ACTIVE, EnumSet.of(ON_NOTICE, SUSPENDED),
            SUSPENDED, EnumSet.of(ACTIVE, EXITED),
            ON_NOTICE, EnumSet.of(EXITED),
            EXITED, EnumSet.noneOf(EmployeeStatus.class));

    public boolean canMoveTo(EmployeeStatus next) {
        return ALLOWED.get(this).contains(next);
    }

    /** Counts as employed for leave accrual and attendance (D-05). */
    public boolean isEmployed() {
        return this == PROBATION || this == ACTIVE || this == ON_NOTICE || this == SUSPENDED;
    }
}
