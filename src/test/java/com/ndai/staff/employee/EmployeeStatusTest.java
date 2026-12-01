package com.ndai.staff.employee;

import org.junit.jupiter.api.Test;

import static com.ndai.staff.employee.EmployeeStatus.*;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EmployeeStatusTest {

    @Test
    void PE_04_allowed_transitions() {
        assertTrue(ONBOARDING.canMoveTo(PROBATION));
        assertTrue(ONBOARDING.canMoveTo(ACTIVE));
        assertTrue(PROBATION.canMoveTo(PROBATION)); // extension
        assertTrue(ACTIVE.canMoveTo(ON_NOTICE));
        assertTrue(ON_NOTICE.canMoveTo(EXITED));
        assertTrue(SUSPENDED.canMoveTo(ACTIVE));
    }

    @Test
    void PE_04_everything_else_is_refused() {
        assertFalse(ONBOARDING.canMoveTo(EXITED));
        assertFalse(ACTIVE.canMoveTo(EXITED)); // must go through notice
        assertFalse(EXITED.canMoveTo(ACTIVE));
        assertFalse(ON_NOTICE.canMoveTo(ACTIVE));
    }
}
