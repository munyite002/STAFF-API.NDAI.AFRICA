package com.ndai.staff.attendance;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ndai.staff.attendance.AttendanceRecords.AbsenceNotice;
import com.ndai.staff.attendance.AttendanceRecords.Punch;
import com.ndai.staff.attendance.AttendanceRules.DayStatus;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.UUID;

final class AttendanceDtos {

    private AttendanceDtos() {
    }

    /** lat/lng/accuracy (metres) are needed only where your location checks clock-ins. */
    record ClockRequest(@NotNull @Pattern(regexp = "IN|OUT") String direction, BigDecimal lat, BigDecimal lng, Integer accuracy) {
    }

    record PunchResponse(UUID id, Instant ts, String direction) {
        static PunchResponse of(Punch p) {
            return new PunchResponse(p.getId(), p.ts, p.direction);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ClockState(boolean clockedIn, PunchResponse lastPunch) {
    }

    /** One person's day. Times are local to the org. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record DayResponse(UUID employeeId, String employeeName, LocalDate date, DayStatus status, boolean late, boolean half,
                       boolean missingOut, LocalTime firstIn, LocalTime lastOut, Integer workedMinutes) {
    }

    /** closed=false means provisional: worked out live from the days so far. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record MonthResponse(UUID employeeId, String employeeName, String period, BigDecimal expectedDays,
                         BigDecimal presentDays, int absentWithNotice, int absentNoNotice, int lateDays,
                         BigDecimal attendancePct, boolean closed) {
    }

    record NoticeRequest(/** Defaults to me. A manager may file for a direct report. */ UUID employeeId,
                         @NotNull LocalDate date,
                         @NotNull @Pattern(regexp = "SICK|EMERGENCY|OTHER") String reason,
                         @Size(max = 1000) String note) {
    }

    record NoticeResponse(UUID id, UUID employeeId, LocalDate date, String reason, String note, Instant submittedAt,
                          boolean beforeStart) {
        static NoticeResponse of(AbsenceNotice n, boolean beforeStart) {
            return new NoticeResponse(n.getId(), n.employeeId, n.date, n.reason, n.note, n.submittedAt, beforeStart);
        }
    }

    record ReopenRequest(@NotNull @Size(min = 5, max = 500) String reason) {
    }
}
