package com.ndai.staff.org;

import com.ndai.staff.audit.AuditService;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.TenantEntity;
import com.ndai.staff.org.OrgRepositories.DepartmentRepository;
import com.ndai.staff.org.OrgRepositories.HolidayRepository;
import com.ndai.staff.org.OrgRepositories.LocationRepository;
import com.ndai.staff.org.OrgRepositories.PositionRepository;
import com.ndai.staff.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.MonthDay;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Org settings and reference data. Read: everyone. Write: Org Admin and HR. Simple CRUD, so no separate service. */
@Tag(name = "org")
@RestController
@RequestMapping("/api/v1")
class OrgController {

    // ---------- DTOs ----------
    record OrgResponse(UUID id, String name, String slug, String timezone, String currency, String employeeNumberPrefix,
                       Set<DayOfWeek> workDays, LocalTime workStart, LocalTime workEnd, int graceMinutes, int halfDayMinutes,
                       java.math.BigDecimal carryForwardCap, int carryForwardExpiryMonths, int payoutDivisor,
                       int maxConcurrentOutPct, UUID itAssigneeId, boolean reviewCalibration, int privacyNoticeVersion,
                       String privacyNoticeText, String hostingRegion, int retentionYears, boolean birthdayPosts) {
        static OrgResponse of(Organization o) {
            return new OrgResponse(o.getId(), o.getName(), o.getSlug(), o.getTimezone(), o.getCurrency(),
                    o.getEmployeeNumberPrefix(), o.workDaySet(), o.getWorkStart(), o.getWorkEnd(), o.getGraceMinutes(),
                    o.getHalfDayMinutes(), o.getCarryForwardCap(), o.getCarryForwardExpiryMonths(), o.getPayoutDivisor(),
                    o.getMaxConcurrentOutPct(), o.getItAssigneeId(), o.isReviewCalibration(), o.getPrivacyNoticeVersion(),
                    o.getPrivacyNoticeText(), o.getHostingRegion(), o.getRetentionYears(), o.isBirthdayPosts());
        }
    }

    /** Send only the fields that change. */
    record OrgPatch(@Size(min = 2, max = 160) String name, String timezone, @Pattern(regexp = "^[A-Z]{3}$") String currency,
                    @Pattern(regexp = "^[A-Z]{1,10}$") String employeeNumberPrefix, Set<DayOfWeek> workDays,
                    LocalTime workStart, LocalTime workEnd, @Min(0) @Max(120) Integer graceMinutes,
                    @Min(30) @Max(720) Integer halfDayMinutes,
                    @jakarta.validation.constraints.DecimalMin("0") java.math.BigDecimal carryForwardCap,
                    @Min(0) @Max(24) Integer carryForwardExpiryMonths, @Min(1) @Max(31) Integer payoutDivisor,
                    @Min(1) @Max(100) Integer maxConcurrentOutPct, UUID itAssigneeId, Boolean reviewCalibration,
                    @Size(min = 20, max = 20000) String privacyNoticeText, @Size(max = 60) String hostingRegion,
                    @Min(1) @Max(30) Integer retentionYears, Boolean birthdayPosts) {
    }

    record DepartmentRequest(@NotBlank @Size(max = 120) String name, @Size(max = 20) String code, UUID parentId,
                             UUID headEmployeeId) {
    }

    record DepartmentResponse(UUID id, String name, String code, UUID parentId, UUID headEmployeeId) {
        static DepartmentResponse of(Department d) {
            return new DepartmentResponse(d.getId(), d.getName(), d.getCode(), d.getParentId(), d.getHeadEmployeeId());
        }
    }

    record PositionRequest(@NotBlank @Size(max = 120) String title, UUID departmentId, @Size(max = 40) String grade) {
    }

    record PositionResponse(UUID id, String title, UUID departmentId, String grade) {
        static PositionResponse of(Position p) {
            return new PositionResponse(p.getId(), p.getTitle(), p.getDepartmentId(), p.getGrade());
        }
    }

    record LocationRequest(@NotBlank @Size(max = 120) String name, @Size(max = 255) String address,
                           java.math.BigDecimal lat, java.math.BigDecimal lng, @Min(10) @Max(100000) Integer radiusM,
                           /** Comma-separated IPs or CIDR ranges, e.g. 196.201.0.0/16 */ @Size(max = 1000) String ipAllowlist,
                           boolean requireCheck) {
    }

    record LocationResponse(UUID id, String name, String address, java.math.BigDecimal lat, java.math.BigDecimal lng,
                            Integer radiusM, String ipAllowlist, boolean requireCheck) {
        static LocationResponse of(Location l) {
            return new LocationResponse(l.getId(), l.getName(), l.getAddress(), l.lat, l.lng, l.radiusM, l.ipAllowlist, l.requireCheck);
        }
    }

    record HolidayRequest(@NotNull LocalDate date, @NotBlank @Size(max = 120) String name) {
    }

    record HolidayResponse(UUID id, LocalDate date, String name, boolean confirmed) {
        static HolidayResponse of(Holiday h) {
            return new HolidayResponse(h.getId(), h.getDate(), h.getName(), h.isConfirmed());
        }
    }

    record ConfirmHoliday(@NotNull LocalDate date) {
    }

    // Fixed-date Kenyan public holidays. Movable ones (Good Friday, Easter Monday, Idd-ul-Fitr, Idd-ul-Adha)
    // are added by HR each year: never hardcoded (OR-05).
    private static final Map<MonthDay, String> KENYA_FIXED = Map.of(
            MonthDay.of(1, 1), "New Year's Day",
            MonthDay.of(5, 1), "Labour Day",
            MonthDay.of(6, 1), "Madaraka Day",
            MonthDay.of(10, 10), "Mazingira Day",
            MonthDay.of(10, 20), "Mashujaa Day",
            MonthDay.of(12, 12), "Jamhuri Day",
            MonthDay.of(12, 25), "Christmas Day",
            MonthDay.of(12, 26), "Boxing Day");

    private static final String HR = "hasAnyRole('ORG_ADMIN','HR')";

    private final OrganizationRepository orgs;
    private final DepartmentRepository departments;
    private final PositionRepository positions;
    private final LocationRepository locations;
    private final HolidayRepository holidays;
    private final AuditService audit;
    private final ScheduleService schedules;
    private final com.ndai.staff.leave.LeaveExtras leaveExtras;
    private final com.ndai.staff.attendance.AttendanceTotals attendanceTotals;
    private final com.ndai.staff.employee.EmployeeService employeeLookup;

    OrgController(OrganizationRepository orgs, DepartmentRepository departments, PositionRepository positions,
                  LocationRepository locations, HolidayRepository holidays, AuditService audit, ScheduleService schedules,
                  com.ndai.staff.leave.LeaveExtras leaveExtras, com.ndai.staff.attendance.AttendanceTotals attendanceTotals,
                  com.ndai.staff.employee.EmployeeService employeeLookup) {
        this.schedules = schedules;
        this.leaveExtras = leaveExtras;
        this.attendanceTotals = attendanceTotals;
        this.employeeLookup = employeeLookup;
        this.orgs = orgs;
        this.departments = departments;
        this.positions = positions;
        this.locations = locations;
        this.holidays = holidays;
        this.audit = audit;
    }

    // ---------- Organization ----------
    @Operation(summary = "Current organization and its work settings")
    @GetMapping("/org")
    @Transactional(readOnly = true)
    OrgResponse getOrg() {
        return OrgResponse.of(orgs.require(CurrentUser.get().orgId()));
    }

    @Operation(summary = "Update organization settings (Admin, HR)")
    @PatchMapping("/org")
    @PreAuthorize(HR)
    @Transactional
    OrgResponse patchOrg(@Valid @RequestBody OrgPatch p) {
        Organization o = orgs.require(CurrentUser.get().orgId());
        if (p.name() != null) o.setName(p.name().trim());
        if (p.timezone() != null) {
            try {
                ZoneId.of(p.timezone());
            } catch (DateTimeException e) {
                throw ApiException.badRequest("Unknown timezone " + p.timezone());
            }
            o.setTimezone(p.timezone());
        }
        if (p.currency() != null) o.setCurrency(p.currency());
        if (p.employeeNumberPrefix() != null) o.setEmployeeNumberPrefix(p.employeeNumberPrefix());
        if (p.workDays() != null) {
            if (p.workDays().isEmpty()) throw ApiException.badRequest("workDays can't be empty");
            o.setWorkDaySet(p.workDays());
        }
        if (p.workStart() != null) o.setWorkStart(p.workStart());
        if (p.workEnd() != null) o.setWorkEnd(p.workEnd());
        if (!o.getWorkEnd().isAfter(o.getWorkStart())) throw ApiException.badRequest("workEnd must be after workStart");
        if (p.graceMinutes() != null) o.setGraceMinutes(p.graceMinutes());
        if (p.halfDayMinutes() != null) o.setHalfDayMinutes(p.halfDayMinutes());
        if (p.carryForwardCap() != null) o.setCarryForwardCap(p.carryForwardCap());
        if (p.carryForwardExpiryMonths() != null) o.setCarryForwardExpiryMonths(p.carryForwardExpiryMonths());
        if (p.payoutDivisor() != null) o.setPayoutDivisor(p.payoutDivisor());
        if (p.maxConcurrentOutPct() != null) o.setMaxConcurrentOutPct(p.maxConcurrentOutPct());
        if (p.itAssigneeId() != null) o.setItAssigneeId(p.itAssigneeId());
        if (p.reviewCalibration() != null) o.setReviewCalibration(p.reviewCalibration());
        if (p.privacyNoticeText() != null) o.setPrivacyNoticeText(p.privacyNoticeText().trim()); // a new text needs acknowledging again
        if (p.hostingRegion() != null) o.setHostingRegion(p.hostingRegion());
        if (p.retentionYears() != null) o.setRetentionYears(p.retentionYears());
        if (p.birthdayPosts() != null) o.setBirthdayPosts(p.birthdayPosts());
        audit.record("org.update", "organization", o.getId(), String.valueOf(p));
        return OrgResponse.of(o);
    }

    // ---------- Departments ----------
    @GetMapping("/departments")
    @Transactional(readOnly = true)
    List<DepartmentResponse> listDepartments() {
        return departments.findAllByOrderByName().stream().map(DepartmentResponse::of).toList();
    }

    @PostMapping("/departments")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(HR)
    @Transactional
    DepartmentResponse createDepartment(@Valid @RequestBody DepartmentRequest r) {
        Department d = departments.save(applyDepartment(new Department(r.name()), r));
        audit.record("department.create", "department", d.getId(), d.getName());
        return DepartmentResponse.of(d);
    }

    @PutMapping("/departments/{id}")
    @PreAuthorize(HR)
    @Transactional
    DepartmentResponse updateDepartment(@PathVariable UUID id, @Valid @RequestBody DepartmentRequest r) {
        Department d = TenantEntity.owned(departments.findById(id), "Department");
        applyDepartment(d, r);
        audit.record("department.update", "department", id, d.getName());
        return DepartmentResponse.of(d);
    }

    @Operation(summary = "Delete a department. Refused (409) while anyone or anything still uses it")
    @DeleteMapping("/departments/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize(HR)
    @Transactional
    void deleteDepartment(@PathVariable UUID id) {
        Department d = TenantEntity.owned(departments.findById(id), "Department");
        departments.delete(d);
        departments.flush(); // surface the FK violation (still in use) as 409 here, not at commit
        audit.record("department.delete", "department", id, d.getName());
    }

    private Department applyDepartment(Department d, DepartmentRequest r) {
        d.setName(r.name().trim());
        d.setCode(r.code());
        // OR-03: a department can't be its own ancestor.
        if (r.parentId() != null) {
            Set<UUID> seen = new HashSet<>();
            UUID cursor = r.parentId();
            while (cursor != null) {
                if (cursor.equals(d.getId()) || !seen.add(cursor)) {
                    throw ApiException.conflict("DEPARTMENT_CYCLE", "A department can't sit under itself");
                }
                cursor = TenantEntity.owned(departments.findById(cursor), "Parent department").getParentId();
            }
        }
        d.setParentId(r.parentId());
        d.setHeadEmployeeId(r.headEmployeeId());
        return d;
    }

    // ---------- Positions ----------
    @GetMapping("/positions")
    @Transactional(readOnly = true)
    List<PositionResponse> listPositions() {
        return positions.findAllByOrderByTitle().stream().map(PositionResponse::of).toList();
    }

    @PostMapping("/positions")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(HR)
    @Transactional
    PositionResponse createPosition(@Valid @RequestBody PositionRequest r) {
        Position p = new Position(r.title().trim());
        applyPosition(p, r);
        return PositionResponse.of(positions.save(p));
    }

    @PutMapping("/positions/{id}")
    @PreAuthorize(HR)
    @Transactional
    PositionResponse updatePosition(@PathVariable UUID id, @Valid @RequestBody PositionRequest r) {
        Position p = TenantEntity.owned(positions.findById(id), "Position");
        applyPosition(p, r);
        return PositionResponse.of(p);
    }

    @DeleteMapping("/positions/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize(HR)
    @Transactional
    void deletePosition(@PathVariable UUID id) {
        positions.delete(TenantEntity.owned(positions.findById(id), "Position"));
        positions.flush();
    }

    private void applyPosition(Position p, PositionRequest r) {
        if (r.departmentId() != null && !departments.existsById(r.departmentId())) {
            throw ApiException.notFound("Department");
        }
        p.setTitle(r.title().trim());
        p.setDepartmentId(r.departmentId());
        p.setGrade(r.grade());
    }

    // ---------- Locations ----------
    @GetMapping("/locations")
    @Transactional(readOnly = true)
    List<LocationResponse> listLocations() {
        return locations.findAllByOrderByName().stream().map(LocationResponse::of).toList();
    }

    @PostMapping("/locations")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(HR)
    @Transactional
    LocationResponse createLocation(@Valid @RequestBody LocationRequest r) {
        Location l = new Location(r.name().trim());
        applyLocation(l, r);
        return LocationResponse.of(locations.save(l));
    }

    @PutMapping("/locations/{id}")
    @PreAuthorize(HR)
    @Transactional
    LocationResponse updateLocation(@PathVariable UUID id, @Valid @RequestBody LocationRequest r) {
        Location l = TenantEntity.owned(locations.findById(id), "Location");
        applyLocation(l, r);
        return LocationResponse.of(l);
    }

    @DeleteMapping("/locations/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize(HR)
    @Transactional
    void deleteLocation(@PathVariable UUID id) {
        locations.delete(TenantEntity.owned(locations.findById(id), "Location"));
        locations.flush();
    }

    // ---------- Holidays ----------
    @Operation(summary = "Holidays in a year (default: this year)")
    @GetMapping("/holidays")
    @Transactional(readOnly = true)
    List<HolidayResponse> listHolidays(@RequestParam(required = false) Integer year) {
        int y = year != null ? year : orgs.require(CurrentUser.get().orgId()).today().getYear();
        return holidays.findAllForYear(LocalDate.of(y, 1, 1), LocalDate.of(y, 12, 31), "% " + y)
                .stream().map(HolidayResponse::of).toList();
    }

    @PostMapping("/holidays")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(HR)
    @Transactional
    HolidayResponse createHoliday(@Valid @RequestBody HolidayRequest r) {
        requireOpenMonth(r.date());
        Holiday h = holidays.saveAndFlush(new Holiday(r.date(), r.name().trim()));
        leaveExtras.recountForDate(r.date());
        audit.record("holiday.create", "holiday", h.getId(), r.date() + " " + r.name());
        return HolidayResponse.of(h);
    }

    @PutMapping("/holidays/{id}")
    @PreAuthorize(HR)
    @Transactional
    HolidayResponse updateHoliday(@PathVariable UUID id, @Valid @RequestBody HolidayRequest r) {
        Holiday h = TenantEntity.owned(holidays.findById(id), "Holiday");
        LocalDate old = h.getDate();
        if (old != null) requireOpenMonth(old);
        requireOpenMonth(r.date());
        h.setDate(r.date());
        h.setName(r.name().trim());
        h.setConfirmed(true);
        holidays.flush();
        if (old != null) leaveExtras.recountForDate(old);
        leaveExtras.recountForDate(r.date());
        audit.record("holiday.update", "holiday", id, r.date() + " " + r.name());
        return HolidayResponse.of(h);
    }

    @DeleteMapping("/holidays/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize(HR)
    @Transactional
    void deleteHoliday(@PathVariable UUID id) {
        Holiday h = TenantEntity.owned(holidays.findById(id), "Holiday");
        LocalDate date = h.getDate();
        if (date != null) requireOpenMonth(date);
        holidays.delete(h);
        holidays.flush();
        if (date != null) leaveExtras.recountForDate(date);
        audit.record("holiday.delete", "holiday", id, null);
    }

    @Operation(summary = "Set and confirm the date of a movable holiday (Easter, Idd). Only confirmed holidays count")
    @PostMapping("/holidays/{id}/confirm")
    @PreAuthorize(HR)
    @Transactional
    HolidayResponse confirmHoliday(@PathVariable UUID id, @Valid @RequestBody ConfirmHoliday r) {
        Holiday h = TenantEntity.owned(holidays.findById(id), "Holiday");
        requireOpenMonth(r.date());
        h.setDate(r.date());
        h.setConfirmed(true);
        holidays.flush();
        leaveExtras.recountForDate(r.date());
        audit.record("holiday.confirm", "holiday", id, r.date().toString());
        return HolidayResponse.of(h);
    }

    /** OR-06: dates in a closed attendance month can't change. */
    private void requireOpenMonth(LocalDate date) {
        if (attendanceTotals.isClosed(java.time.YearMonth.from(date))) {
            throw ApiException.conflict("MONTH_CLOSED", java.time.YearMonth.from(date) + " is closed for attendance");
        }
    }

    private void applyLocation(Location l, LocationRequest r) {
        if (r.requireCheck() && (r.lat() == null || r.lng() == null || r.radiusM() == null)
                && (r.ipAllowlist() == null || r.ipAllowlist().isBlank())) {
            throw ApiException.badRequest("A location that checks clock-ins needs a geofence (lat, lng, radiusM) or an IP allowlist");
        }
        l.setName(r.name().trim());
        l.setAddress(r.address());
        l.lat = r.lat();
        l.lng = r.lng();
        l.radiusM = r.radiusM();
        l.ipAllowlist = r.ipAllowlist();
        l.requireCheck = r.requireCheck();
    }

    // ---------- Work schedules ----------
    @GetMapping("/work-schedules")
    @PreAuthorize(HR)
    List<ScheduleService.ScheduleResponse> schedules() {
        return schedules.list();
    }

    @PostMapping("/work-schedules")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(HR)
    ScheduleService.ScheduleResponse createSchedule(@Valid @RequestBody ScheduleService.ScheduleInput r) {
        return schedules.save(null, r);
    }

    @PutMapping("/work-schedules/{id}")
    @PreAuthorize(HR)
    ScheduleService.ScheduleResponse updateSchedule(@PathVariable UUID id, @Valid @RequestBody ScheduleService.ScheduleInput r) {
        return schedules.save(id, r);
    }

    @DeleteMapping("/work-schedules/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize(HR)
    void deleteSchedule(@PathVariable UUID id) {
        schedules.delete(id);
    }

    @Operation(summary = "Assign a schedule to someone from a date (today or later). Without one, the org schedule applies")
    @PutMapping("/employees/{id}/work-schedule")
    @PreAuthorize(HR)
    List<ScheduleService.AssignmentResponse> assignSchedule(@PathVariable UUID id, @Valid @RequestBody ScheduleService.AssignInput r) {
        employeeLookup.require(id);
        return schedules.assign(id, r);
    }

    @GetMapping("/employees/{id}/work-schedule")
    @PreAuthorize(HR)
    List<ScheduleService.AssignmentResponse> scheduleHistory(@PathVariable UUID id) {
        employeeLookup.require(id);
        return schedules.history(id);
    }

    @Operation(summary = "Add Kenya's fixed-date public holidays for a year. Movable ones (Easter, Idd) must be added by hand")
    @PostMapping("/holidays/seed")
    @PreAuthorize(HR)
    @Transactional
    List<HolidayResponse> seedHolidays(@RequestParam int year) {
        if (year < 2000 || year > 2100) throw ApiException.badRequest("year out of range");
        List<HolidayResponse> added = new ArrayList<>();
        KENYA_FIXED.forEach((day, name) -> {
            LocalDate date = day.atYear(year);
            if (!holidays.existsByDate(date)) {
                added.add(HolidayResponse.of(holidays.save(new Holiday(date, name))));
            }
        });
        // OR-05: movable holidays are created unconfirmed with no date; HR confirms each year.
        for (String movable : List.of("Good Friday", "Easter Monday", "Idd-ul-Fitr", "Idd-ul-Adha")) {
            String name = movable + " " + year;
            if (!holidays.existsByName(name)) {
                Holiday h = new Holiday(null, name);
                h.setConfirmed(false);
                added.add(HolidayResponse.of(holidays.save(h)));
            }
        }
        added.sort(java.util.Comparator.comparing(HolidayResponse::date, java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder())));
        return added;
    }
}
