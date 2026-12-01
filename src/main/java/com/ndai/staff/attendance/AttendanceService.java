package com.ndai.staff.attendance;

import com.ndai.staff.attendance.AttendanceDtos.ClockState;
import com.ndai.staff.attendance.AttendanceDtos.DayResponse;
import com.ndai.staff.attendance.AttendanceDtos.MonthResponse;
import com.ndai.staff.attendance.AttendanceDtos.NoticeRequest;
import com.ndai.staff.attendance.AttendanceDtos.NoticeResponse;
import com.ndai.staff.attendance.AttendanceDtos.PunchResponse;
import com.ndai.staff.attendance.AttendanceRecords.AbsenceNotice;
import com.ndai.staff.attendance.AttendanceRecords.AbsenceNoticeRepository;
import com.ndai.staff.attendance.AttendanceRecords.ClosedPeriod;
import com.ndai.staff.attendance.AttendanceRecords.ClosedPeriodRepository;
import com.ndai.staff.attendance.AttendanceRecords.MonthSnapshot;
import com.ndai.staff.attendance.AttendanceRecords.MonthSnapshotRepository;
import com.ndai.staff.attendance.AttendanceRecords.Punch;
import com.ndai.staff.attendance.AttendanceRecords.PunchRepository;
import com.ndai.staff.attendance.AttendanceRules.DayInput;
import com.ndai.staff.attendance.AttendanceRules.DayResult;
import com.ndai.staff.attendance.AttendanceRules.Leave;
import com.ndai.staff.attendance.AttendanceRules.MonthSummary;
import com.ndai.staff.attendance.AttendanceRules.PunchView;
import com.ndai.staff.attendance.AttendanceRules.Settings;
import com.ndai.staff.audit.AuditService;
import com.ndai.staff.org.ScheduleService;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.employee.Employee;
import com.ndai.staff.employee.EmployeeRepository;
import com.ndai.staff.employee.EmployeeService;
import com.ndai.staff.leave.LeaveRepositories.LeaveRequestRepository;
import com.ndai.staff.leave.LeaveRequest;
import com.ndai.staff.org.Holiday;
import com.ndai.staff.org.OrgRepositories.HolidayRepository;
import com.ndai.staff.org.Organization;
import com.ndai.staff.org.OrganizationRepository;
import com.ndai.staff.security.CurrentUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
class AttendanceService {

    private static final Duration DOUBLE_TAP = Duration.ofSeconds(60);

    private final PunchRepository punches;
    private final AbsenceNoticeRepository notices;
    private final ClosedPeriodRepository closedPeriods;
    private final MonthSnapshotRepository snapshots;
    private final EmployeeService employeeService;
    private final EmployeeRepository employees;
    private final LeaveRequestRepository leaveRequests;
    private final HolidayRepository holidays;
    private final OrganizationRepository orgs;
    private final AuditService audit;
    private final ScheduleService schedules;
    private final AttendanceCapture capture;
    private final com.ndai.staff.org.OrgRepositories.LocationRepository locations;
    private final com.ndai.staff.inbox.InboxService inbox;

    AttendanceService(PunchRepository punches, AbsenceNoticeRepository notices, ClosedPeriodRepository closedPeriods,
                      MonthSnapshotRepository snapshots, EmployeeService employeeService, EmployeeRepository employees,
                      LeaveRequestRepository leaveRequests, HolidayRepository holidays, OrganizationRepository orgs,
                      AuditService audit, ScheduleService schedules,
                      @org.springframework.context.annotation.Lazy AttendanceCapture capture,
                      com.ndai.staff.org.OrgRepositories.LocationRepository locations, com.ndai.staff.inbox.InboxService inbox) {
        this.schedules = schedules;
        this.capture = capture;
        this.locations = locations;
        this.inbox = inbox;
        this.punches = punches;
        this.notices = notices;
        this.closedPeriods = closedPeriods;
        this.snapshots = snapshots;
        this.employeeService = employeeService;
        this.employees = employees;
        this.leaveRequests = leaveRequests;
        this.holidays = holidays;
        this.orgs = orgs;
        this.audit = audit;
    }

    // ---------- Clock ----------

    @Transactional
    PunchResponse clock(String direction, String ip, java.math.BigDecimal lat, java.math.BigDecimal lng, Integer accuracy) {
        Organization org = org();
        // Lock the employee so two quick taps can't both pass the checks below.
        Employee e = employees.findLocked(CurrentUser.get().requireEmployeeId()).orElseThrow();
        if (!e.employedOn(org.today())) throw ApiException.forbidden();
        boolean checked = e.getLocationId() != null && locations.findById(e.getLocationId())
                .map(l -> LocationCheck.require(l, ip, lat, lng, accuracy)).orElse(false);
        Instant now = Instant.now();
        Punch last = punches.findTopByEmployeeIdOrderByTsDesc(e.getId()).orElse(null);
        boolean lastToday = last != null && last.ts.atZone(org.zone()).toLocalDate().equals(org.today());
        boolean open = lastToday && last.isIn();
        // AT-02: a double tap within 60 seconds returns the first punch.
        if (last != null && last.direction.equals(direction) && Duration.between(last.ts, now).compareTo(DOUBLE_TAP) < 0) {
            return PunchResponse.of(last);
        }
        if ("OUT".equals(direction) && !open) throw ApiException.conflict("NO_OPEN_CLOCK_IN", "Clock in first");
        if ("IN".equals(direction) && open) throw ApiException.conflict("ALREADY_CLOCKED_IN", "You're already clocked in");
        Punch p = new Punch();
        p.employeeId = e.getId();
        p.ts = now;
        p.direction = direction;
        p.source = "WEB";
        p.ip = ip;
        if (checked) { // AT-05: GPS is kept only where a location check needs it
            p.lat = lat;
            p.lng = lng;
        }
        return PunchResponse.of(punches.save(p));
    }

    @Transactional(readOnly = true)
    ClockState clockState() {
        Organization org = org();
        Punch last = punches.findTopByEmployeeIdOrderByTsDesc(CurrentUser.get().requireEmployeeId()).orElse(null);
        if (last == null || !last.ts.atZone(org.zone()).toLocalDate().equals(org.today())) return new ClockState(false, null);
        return new ClockState(last.isIn(), PunchResponse.of(last));
    }

    // ---------- Days ----------

    @Transactional(readOnly = true)
    List<DayResponse> days(UUID employeeId, LocalDate from, LocalDate to) {
        if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) > 62) {
            throw ApiException.badRequest("Range must be 0 to 62 days");
        }
        Employee e = employeeService.requireInScope(employeeId, false);
        return computeDays(List.of(e), from, to, org()).get(e.getId()).stream().map(d -> toResponse(e, d)).toList();
    }

    /** Who's in today, for everyone the caller may see. One set of queries, however many people (AT-24). */
    @Transactional(readOnly = true)
    List<DayResponse> today() {
        Organization org = org();
        List<Employee> people = employeeService.visibleEmployees(false);
        Map<UUID, List<DayResult>> days = computeDays(people, org.today(), org.today(), org);
        return people.stream().map(e -> toResponse(e, days.get(e.getId()).getFirst())).toList();
    }

    // ---------- Months ----------

    @Transactional(readOnly = true)
    List<MonthResponse> months(YearMonth period) {
        Organization org = org();
        List<Employee> people = employeeService.visibleEmployees(true);
        Map<UUID, Employee> byId = people.stream().collect(Collectors.toMap(Employee::getId, Function.identity()));
        if (closedPeriods.findByPeriod(period.toString()).isPresent()) {
            return snapshots.findByPeriod(period.toString()).stream().filter(s -> byId.containsKey(s.employeeId))
                    .map(s -> new MonthResponse(s.employeeId, byId.get(s.employeeId).displayName(), s.period,
                            s.expectedDays, s.presentDays, s.absentWithNotice, s.absentNoNotice, s.lateDays,
                            s.attendancePct, true))
                    .toList();
        }
        Map<UUID, MonthSummary> live = summarize(people, period, org);
        return people.stream().filter(e -> live.containsKey(e.getId())).map(e -> {
            MonthSummary m = live.get(e.getId());
            return new MonthResponse(e.getId(), e.displayName(), period.toString(), m.expectedDays(), m.presentDays(),
                    m.absentWithNotice(), m.absentNoNotice(), m.lateDays(), m.attendancePct(), false);
        }).toList();
    }

    /** AT-21: stores a snapshot per person and locks the month. Refused for the current or a future month. */
    @Transactional
    List<MonthResponse> close(YearMonth period, boolean acknowledgeExceptions) {
        CurrentUser u = CurrentUser.get();
        Organization org = org();
        if (!period.isBefore(YearMonth.from(org.today()))) {
            throw ApiException.conflict("MONTH_NOT_ENDED", "Only a month that has ended can be closed");
        }
        if (closedPeriods.findByPeriod(period.toString()).isPresent()) {
            throw ApiException.conflict("MONTH_CLOSED", period + " is already closed");
        }
        // AT-21: the exceptions left must be acknowledged before closing.
        var exceptions = capture.exceptions(period);
        if (!exceptions.isEmpty() && !acknowledgeExceptions) {
            throw ApiException.conflict("EXCEPTIONS_OPEN", exceptions.size() + " exceptions are still open. Review them, or close with acknowledgeExceptions=true")
                    .withDetails(java.util.Map.of("exceptions", exceptions));
        }
        List<Employee> people = employees.findAll();
        Map<UUID, MonthSummary> summaries = summarize(people, period, org);
        summaries.forEach((employeeId, m) -> {
            MonthSnapshot s = new MonthSnapshot();
            s.employeeId = employeeId;
            s.period = period.toString();
            s.expectedDays = m.expectedDays();
            s.presentDays = m.presentDays();
            s.absentWithNotice = m.absentWithNotice();
            s.absentNoNotice = m.absentNoNotice();
            s.lateDays = m.lateDays();
            s.attendancePct = m.attendancePct();
            snapshots.save(s);
        });
        ClosedPeriod closed = new ClosedPeriod();
        closed.period = period.toString();
        closed.closedBy = u.userId();
        closedPeriods.saveAndFlush(closed); // unique (org, period): a parallel close gets 409
        audit.record("attendance.close", "attendance_period", closed.getId(), period + ", " + summaries.size() + " people");
        return months(period);
    }

    @Transactional
    void reopen(YearMonth period, String reason) {
        ClosedPeriod closed = closedPeriods.findByPeriod(period.toString())
                .orElseThrow(() -> ApiException.notFound("Closed month " + period));
        snapshots.deleteByPeriod(period.toString());
        closedPeriods.delete(closed);
        audit.record("attendance.reopen", "attendance_period", closed.getId(), period + ": " + reason.trim());
    }

    // ---------- Absence notices ----------

    @Transactional
    NoticeResponse fileNotice(NoticeRequest r) {
        CurrentUser u = CurrentUser.get();
        Organization org = org();
        UUID employeeId = r.employeeId() != null ? r.employeeId() : u.requireEmployeeId();
        Employee e = employeeService.require(employeeId);
        if (!u.isSelf(employeeId) && !EmployeeService.isDirectReport(e, u) && !u.isHr()) {
            throw ApiException.notFound("Employee");
        }
        if (r.date().isBefore(org.today())) throw ApiException.badRequest("A notice is for today or a later date"); // AT-10
        AbsenceNotice n = new AbsenceNotice();
        n.employeeId = employeeId;
        n.date = r.date();
        n.reason = r.reason();
        n.note = r.note();
        n.submittedBy = u.userId();
        notices.saveAndFlush(n); // one per person per day: a second gets 409
        if (e.getManagerId() != null && !u.isSelf(e.getManagerId())) {
            inbox.notify(e.getManagerId(), com.ndai.staff.inbox.Event.ABSENCE_NOTICE, e.displayName() + " will be absent on " + n.date,
                    null, "/attendance/notices");
        }
        return NoticeResponse.of(n, beforeStart(n, org));
    }

    @Transactional(readOnly = true)
    List<NoticeResponse> notices(LocalDate from, LocalDate to) {
        Organization org = org();
        List<UUID> ids = employeeService.visibleEmployees(false).stream().map(Employee::getId).toList();
        if (ids.isEmpty()) return List.of();
        return notices.findByEmployeeIdInAndDateBetweenOrderByDate(ids, from, to).stream()
                .map(n -> NoticeResponse.of(n, beforeStart(n, org))).toList();
    }

    // ---------- Internals ----------

    Map<UUID, MonthSummary> summarize(List<Employee> people, YearMonth period, Organization org) {
        LocalDate from = period.atDay(1);
        LocalDate to = period.atEndOfMonth();
        // Only people employed at some point in the month.
        List<Employee> inMonth = people.stream()
                .filter(e -> !e.getStartDate().isAfter(to) && (e.getLastWorkingDay() == null || !e.getLastWorkingDay().isBefore(from)))
                .toList();
        Map<UUID, List<DayResult>> days = computeDays(inMonth, from, to, org);
        Map<UUID, MonthSummary> out = new HashMap<>();
        days.forEach((id, list) -> out.put(id, AttendanceRules.summarize(list)));
        return out;
    }

    /** Classifies every day in [from, to] for these people with four queries in total. */
    Map<UUID, List<DayResult>> computeDays(List<Employee> people, LocalDate from, LocalDate to, Organization org) {
        Map<UUID, List<DayResult>> result = new HashMap<>();
        if (people.isEmpty()) return result;
        Set<UUID> ids = people.stream().map(Employee::getId).collect(Collectors.toSet());
        Map<UUID, java.util.function.Function<LocalDate, ScheduleService.Schedule>> schedulesBy = schedules.forEmployees(ids);
        LocalDate today = org.today();
        Map<UUID, Map<LocalDate, AttendanceCapture.Overlay>> overlays = capture.overlays(ids, from, to);

        Instant fromTs = from.atStartOfDay(org.zone()).toInstant();
        Instant toTs = to.plusDays(1).atStartOfDay(org.zone()).toInstant();
        Map<UUID, List<Punch>> punchesBy = punches.findByEmployeeIdInAndTsBetweenOrderByTs(ids, fromTs, toTs).stream()
                .collect(Collectors.groupingBy(p -> p.employeeId));
        Map<UUID, List<AbsenceNotice>> noticesBy = notices.findByEmployeeIdInAndDateBetweenOrderByDate(ids, from, to).stream()
                .collect(Collectors.groupingBy(n -> n.employeeId));
        Map<UUID, List<LeaveRequest>> leaveBy = leaveRequests
                .findInRange(ids, EnumSet.of(LeaveRequest.Status.APPROVED), from, to).stream()
                .collect(Collectors.groupingBy(LeaveRequest::getEmployeeId));
        Set<LocalDate> holidayDates = holidays.findByDateBetweenOrderByDate(from, to).stream()
                .map(Holiday::getDate).collect(Collectors.toSet());

        for (Employee e : people) {
            List<DayResult> list = new ArrayList<>();
            for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
                LocalDate date = d;
                List<PunchView> dayPunches = punchesBy.getOrDefault(e.getId(), List.of()).stream()
                        .filter(p -> p.ts.atZone(org.zone()).toLocalDate().equals(date))
                        .map(p -> new PunchView(p.ts, p.isIn())).toList();
                // A notice HR reclassified counts as with notice whatever time it arrived.
                Instant notice = noticesBy.getOrDefault(e.getId(), List.of()).stream()
                        .filter(n -> n.date.equals(date)).map(n -> n.reclassifiedReason != null ? Instant.EPOCH : n.submittedAt)
                        .findFirst().orElse(null);
                AttendanceCapture.Overlay overlay = overlays.getOrDefault(e.getId(), Map.of()).get(date);
                if (overlay != null && overlay.firstIn() != null) {
                    dayPunches = new ArrayList<>(List.of(new PunchView(java.time.LocalDateTime.of(date, overlay.firstIn()).atZone(org.zone()).toInstant(), true)));
                    if (overlay.lastOut() != null) {
                        dayPunches.add(new PunchView(java.time.LocalDateTime.of(date, overlay.lastOut()).atZone(org.zone()).toInstant(), false));
                    }
                }
                ScheduleService.Schedule sched = schedulesBy.get(e.getId()).apply(date);
                Settings settings = new Settings(org.zone(), sched.workDays(), sched.start(), sched.graceMinutes(), sched.halfDayMinutes());
                Leave leave = Leave.NONE;
                for (LeaveRequest r : leaveBy.getOrDefault(e.getId(), List.of())) {
                    Boolean half = r.halfOn(date);
                    if (half != null) {
                        leave = half ? Leave.HALF : Leave.FULL;
                        break;
                    }
                }
                list.add(AttendanceRules.classify(new DayInput(date, e.employedOn(date), holidayDates.contains(date),
                        leave, dayPunches, notice, overlay != null && overlay.remote(), overlay == null ? null : overlay.status()),
                        settings, today));
            }
            result.put(e.getId(), list);
        }
        return result;
    }

    private static boolean beforeStart(AbsenceNotice n, Organization org) {
        return n.submittedAt.isBefore(LocalDateTime.of(n.date, org.getWorkStart()).atZone(org.zone()).toInstant());
    }

    private static DayResponse toResponse(Employee e, DayResult d) {
        return new DayResponse(e.getId(), e.displayName(), d.date(), d.status(), d.late(), d.half(), d.missingOut(),
                d.firstIn(), d.lastOut(), d.workedMinutes());
    }

    private Organization org() {
        return orgs.require(CurrentUser.get().orgId());
    }
}
