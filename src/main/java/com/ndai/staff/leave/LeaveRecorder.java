package com.ndai.staff.leave;

import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.UUID;

/** Lets HR turn an absence notice into approved leave (spec 6.3), through the same checks and ledger as any request. */
@Component
public class LeaveRecorder {

    private final LeaveService leave;

    LeaveRecorder(LeaveService leave) {
        this.leave = leave;
    }

    public UUID recordApproved(UUID employeeId, UUID leaveTypeId, LocalDate start, LocalDate end, String reason) {
        return leave.recordApproved(employeeId, leaveTypeId, start, end, reason);
    }
}
