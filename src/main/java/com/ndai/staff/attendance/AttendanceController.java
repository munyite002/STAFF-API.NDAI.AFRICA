package com.ndai.staff.attendance;

import com.ndai.staff.attendance.AttendanceDtos.ClockRequest;
import com.ndai.staff.attendance.AttendanceDtos.ClockState;
import com.ndai.staff.attendance.AttendanceDtos.DayResponse;
import com.ndai.staff.attendance.AttendanceDtos.MonthResponse;
import com.ndai.staff.attendance.AttendanceDtos.NoticeRequest;
import com.ndai.staff.attendance.AttendanceDtos.NoticeResponse;
import com.ndai.staff.attendance.AttendanceDtos.PunchResponse;
import com.ndai.staff.attendance.AttendanceDtos.ReopenRequest;
import com.ndai.staff.common.Periods;
import com.ndai.staff.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@Tag(name = "attendance")
@RestController
@RequestMapping("/api/v1")
class AttendanceController {

    private final AttendanceService service;

    AttendanceController(AttendanceService service) {
        this.service = service;
    }

    @Operation(summary = "Clock in or out. The server's time is used; a repeat tap within 60 seconds returns the first punch")
    @PostMapping("/attendance/clock")
    @ResponseStatus(HttpStatus.CREATED)
    PunchResponse clock(@Valid @RequestBody ClockRequest request, HttpServletRequest http) {
        return service.clock(request.direction(), http.getRemoteAddr(), request.lat(), request.lng(), request.accuracy());
    }

    @Operation(summary = "Am I clocked in right now?")
    @GetMapping("/me/clock")
    ClockState clockState() {
        return service.clockState();
    }

    @Operation(summary = "Today's status for everyone I can see (HR: everyone; manager: self and reports)")
    @GetMapping("/attendance/today")
    List<DayResponse> today() {
        return service.today();
    }

    @Operation(summary = "Day-by-day attendance for one person (default: me), up to 62 days",
            description = "Statuses: NOT_EMPLOYED, WEEKEND, HOLIDAY, ON_LEAVE, PRESENT, HALF_DAY, ABSENT_WITH_NOTICE, "
                    + "ABSENT_NO_NOTICE, EXPECTED (today, nothing yet), UPCOMING")
    @GetMapping("/attendance/days")
    List<DayResponse> days(@RequestParam(required = false) UUID employeeId, @RequestParam LocalDate from,
                           @RequestParam LocalDate to) {
        return service.days(employeeId != null ? employeeId : CurrentUser.get().requireEmployeeId(), from, to);
    }

    @Operation(summary = "Monthly totals: expected, present, absent with/without notice, late, %. closed=false is provisional")
    @GetMapping("/attendance/months")
    List<MonthResponse> months(@RequestParam String period) {
        return service.months(Periods.parse(period));
    }

    @Operation(summary = "Close a finished month: stores everyone's totals and locks them (Admin, HR)")
    @PostMapping("/attendance/months/{period}/close")
    @PreAuthorize("hasAnyRole('ORG_ADMIN','HR')")
    List<MonthResponse> close(@PathVariable String period, @RequestParam(defaultValue = "false") boolean acknowledgeExceptions) {
        return service.close(Periods.parse(period), acknowledgeExceptions);
    }

    @Operation(summary = "Reopen a closed month (Org Admin, with a reason)")
    @PostMapping("/attendance/months/{period}/reopen")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('ORG_ADMIN')")
    void reopen(@PathVariable String period, @Valid @RequestBody ReopenRequest request) {
        service.reopen(Periods.parse(period), request.reason());
    }

    @Operation(summary = "Tell work you'll be absent. Counts as 'with notice' only if sent before the day's start time")
    @PostMapping("/absence-notices")
    @ResponseStatus(HttpStatus.CREATED)
    NoticeResponse fileNotice(@Valid @RequestBody NoticeRequest request) {
        return service.fileNotice(request);
    }

    @GetMapping("/absence-notices")
    List<NoticeResponse> notices(@RequestParam LocalDate from, @RequestParam LocalDate to) {
        return service.notices(from, to);
    }
}
