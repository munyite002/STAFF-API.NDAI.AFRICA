package com.ndai.staff.leave;

import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** The leave calendar's visibility rules (D-13), for the company calendar and dashboards. */
@Component
public class LeaveCalendar {

    public record Entry(UUID employeeId, String employeeName, UUID departmentId, LocalDate startDate, LocalDate endDate,
                        String status, String leaveTypeCode) {
    }

    private final LeaveService leave;

    LeaveCalendar(LeaveService leave) {
        this.leave = leave;
    }

    public List<Entry> entries(LocalDate from, LocalDate to, UUID departmentId) {
        return leave.calendar(from, to, departmentId).stream()
                .map(c -> new Entry(c.employeeId(), c.employeeName(), c.departmentId(), c.startDate(), c.endDate(),
                        c.status().name(), c.leaveTypeCode()))
                .toList();
    }
}
