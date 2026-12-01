package com.ndai.staff.employee;

import java.util.UUID;

/**
 * Published inside the transaction that makes the change; listeners (onboarding checklist, pending policies,
 * task due dates) run in the same transaction, so they commit or roll back together.
 */
public final class EmployeeEvents {

    private EmployeeEvents() {
    }

    public record Created(UUID employeeId) {
    }

    public record StartDateMoved(UUID employeeId, long days) {
    }

    public record StatusChanged(UUID employeeId, EmployeeStatus from, EmployeeStatus to) {
    }

    public record DepartmentChanged(UUID employeeId) {
    }
}
