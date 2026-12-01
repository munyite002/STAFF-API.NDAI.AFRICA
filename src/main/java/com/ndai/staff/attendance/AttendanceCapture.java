package com.ndai.staff.attendance;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ndai.staff.attendance.AttendanceRecords.AbsenceNotice;
import com.ndai.staff.attendance.AttendanceRecords.AbsenceNoticeRepository;
import com.ndai.staff.attendance.AttendanceRecords.ClosedPeriodRepository;
import com.ndai.staff.attendance.AttendanceRecords.MonthSnapshotRepository;
import com.ndai.staff.attendance.AttendanceRecords.Punch;
import com.ndai.staff.attendance.AttendanceRecords.PunchRepository;
import com.ndai.staff.attendance.AttendanceRules.DayResult;
import com.ndai.staff.attendance.AttendanceRules.DayStatus;
import com.ndai.staff.attendance.AttendanceRules.MonthSummary;
import com.ndai.staff.audit.AuditService;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.ImportRecord;
import com.ndai.staff.common.Json;
import com.ndai.staff.common.TenantEntity;
import com.ndai.staff.employee.Employee;
import com.ndai.staff.employee.EmployeeRepository;
import com.ndai.staff.employee.EmployeeService;
import com.ndai.staff.inbox.Event;
import com.ndai.staff.inbox.InboxService;
import com.ndai.staff.inbox.InboxService.NewTask;
import com.ndai.staff.inbox.TaskType;
import com.ndai.staff.leave.LeaveRecorder;
import com.ndai.staff.org.Organization;
import com.ndai.staff.org.OrganizationRepository;
import com.ndai.staff.security.CurrentUser;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Device punches, CSV import, corrections, remote work and notice handling (spec 6.2, 6.3; AT-06, AT-18, AT-22, AT-23). */
@Service
public class AttendanceCapture {

    // ---------- Records ----------
    @Entity(name = "AttendanceDevice")
    @Table(name = "attendance_devices")
    static class Device extends TenantEntity {
        @Column(nullable = false)
        String name;
        @Column(nullable = false)
        String serial;
        @Column(name = "location_id")
        UUID locationId;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    @Entity(name = "DeviceUserMap")
    @Table(name = "device_user_map")
    static class DeviceUser extends TenantEntity {
        @Column(name = "device_id", nullable = false)
        UUID deviceId;
        @Column(name = "device_user_id", nullable = false)
        String deviceUserId;
        @Column(name = "employee_id", nullable = false)
        UUID employeeId;
    }

    @Entity(name = "UnmappedPunch")
    @Table(name = "unmapped_punches")
    static class Unmapped extends TenantEntity {
        @Column(name = "device_id", nullable = false)
        UUID deviceId;
        @Column(name = "device_user_id", nullable = false)
        String deviceUserId;
        @Column(nullable = false)
        Instant ts;
        @Column(nullable = false)
        String direction;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    /** An overlay on a day: punches are never edited (AT-18). */
    @Entity(name = "AttendanceCorrection")
    @Table(name = "attendance_corrections")
    static class Correction extends TenantEntity {
        @Column(name = "employee_id", nullable = false)
        UUID employeeId;
        @Column(nullable = false)
        LocalDate date;
        @Column(name = "status_override")
        String statusOverride;
        @Column(name = "first_in")
        LocalTime firstIn;
        @Column(name = "last_out")
        LocalTime lastOut;
        @Column(nullable = false)
        String reason;
        /** PROPOSED, APPLIED, REJECTED */
        @Column(nullable = false)
        String state;
        @Column(name = "proposed_by", nullable = false)
        UUID proposedBy;
        @Column(name = "decided_by")
        UUID decidedBy;
        @Column(name = "decided_at")
        Instant decidedAt;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    @Entity(name = "RemoteWork")
    @Table(name = "remote_work_requests")
    static class Remote extends TenantEntity {
        @Column(name = "employee_id", nullable = false)
        UUID employeeId;
        @Column(nullable = false)
        LocalDate date;
        String note;
        /** PENDING, APPROVED, REJECTED */
        @Column(nullable = false)
        String status = "PENDING";
        @Column(name = "decided_by")
        UUID decidedBy;
        @Column(name = "decided_at")
        Instant decidedAt;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    interface DeviceRepo extends JpaRepository<Device, UUID> {
        Optional<Device> findBySerial(String serial);

        List<Device> findAllByOrderByName();
    }

    interface DeviceUserRepo extends JpaRepository<DeviceUser, UUID> {
        List<DeviceUser> findByDeviceId(UUID deviceId);
    }

    interface UnmappedRepo extends JpaRepository<Unmapped, UUID> {
        List<Unmapped> findByDeviceIdAndDeviceUserId(UUID deviceId, String deviceUserId);

        boolean existsByDeviceIdAndDeviceUserIdAndTs(UUID deviceId, String deviceUserId, Instant ts);

        long countByTsBetween(Instant from, Instant to);
    }

    interface CorrectionRepo extends JpaRepository<Correction, UUID> {
        @Query("select c from AttendanceCorrection c where c.employeeId in :ids and c.date between :from and :to and c.state = 'APPLIED' order by c.createdAt")
        List<Correction> applied(Collection<UUID> ids, LocalDate from, LocalDate to);

        List<Correction> findByStateOrderByCreatedAt(String state);

        @Query("select c from AttendanceCorrection c where c.id = :id")
        Optional<Correction> findInOrg(UUID id);
    }

    interface RemoteRepo extends JpaRepository<Remote, UUID> {
        @Query("select r from RemoteWork r where r.employeeId in :ids and r.date between :from and :to")
        List<Remote> inRange(Collection<UUID> ids, LocalDate from, LocalDate to);

        @Query("select r from RemoteWork r where r.id = :id")
        Optional<Remote> findInOrg(UUID id);
    }

    // ---------- DTOs ----------
    record Overlay(DayStatus status, LocalTime firstIn, LocalTime lastOut, boolean remote) {
    }

    record DeviceInput(@NotBlank @Size(max = 80) String name, @NotBlank @Size(max = 80) String serial, UUID locationId) {
    }

    record DeviceResponse(UUID id, String name, String serial, UUID locationId, List<MapEntry> users) {
    }

    record MapEntry(@NotBlank @Size(max = 40) String deviceUserId, @NotNull UUID employeeId) {
    }

    record BulkPunch(String deviceUserId, String employeeNumber, @NotNull Instant ts, @NotNull @Pattern(regexp = "IN|OUT") String direction) {
    }

    record BulkRequest(@NotBlank String deviceSerial, @NotNull @Size(max = 1000) List<@Valid BulkPunch> punches) {
    }

    record Rejected(int index, String code) {
    }

    record BulkResult(int accepted, int duplicates, int held, List<Rejected> rejected) {
    }

    record CorrectionInput(@Pattern(regexp = "PRESENT|HALF_DAY|ABSENT_WITH_NOTICE|ABSENT_NO_NOTICE|ON_LEAVE|REMOTE") String status,
                           LocalTime firstIn, LocalTime lastOut, @NotBlank @Size(min = 3, max = 500) String reason) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record CorrectionResponse(UUID id, UUID employeeId, String employeeName, LocalDate date, String status, LocalTime firstIn,
                              LocalTime lastOut, String reason, String state, Instant createdAt) {
    }

    record RemoteInput(@NotNull LocalDate date, @Size(max = 500) String note) {
    }

    record RemoteResponse(UUID id, UUID employeeId, String employeeName, LocalDate date, String note, String status) {
    }

    record ReasonInput(@NotBlank @Size(min = 3, max = 500) String reason) {
    }

    record ConvertInput(@NotNull UUID leaveTypeId, LocalDate endDate) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ImportRow(int row, String employeeNumber, UUID employeeId, String employeeName, LocalDate date, LocalTime timeIn,
                     LocalTime timeOut, String status, List<String> errors) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ImportPreview(UUID importId, String status, int ok, int errors, List<ImportRow> rows, Map<String, Object> result) {
    }

    record GridRow(UUID employeeId, String employeeName, UUID departmentId, List<DayStatus> days, MonthSummary totals) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ExceptionItem(String type, UUID employeeId, String employeeName, LocalDate date, Integer count, String detail) {
    }

    /** AT-22: a correction changed a closed month. Reviews using it get flagged. */
    public record Corrected(UUID employeeId, YearMonth period) {
    }

    private static final Duration FUTURE = Duration.ofMinutes(5);

    private final DeviceRepo devices;
    private final DeviceUserRepo deviceUsers;
    private final UnmappedRepo unmapped;
    private final CorrectionRepo corrections;
    private final RemoteRepo remotes;
    private final PunchRepository punches;
    private final AbsenceNoticeRepository notices;
    private final ClosedPeriodRepository closedPeriods;
    private final MonthSnapshotRepository snapshots;
    private final AttendanceService attendance;
    private final EmployeeService employeeService;
    private final EmployeeRepository employees;
    private final ImportRecord.Repo imports;
    private final LeaveRecorder leave;
    private final InboxService inbox;
    private final OrganizationRepository orgs;
    private final AuditService audit;
    private final ApplicationEventPublisher events;

    AttendanceCapture(DeviceRepo devices, DeviceUserRepo deviceUsers, UnmappedRepo unmapped, CorrectionRepo corrections,
                      RemoteRepo remotes, PunchRepository punches, AbsenceNoticeRepository notices,
                      ClosedPeriodRepository closedPeriods, MonthSnapshotRepository snapshots, AttendanceService attendance,
                      EmployeeService employeeService, EmployeeRepository employees, ImportRecord.Repo imports,
                      LeaveRecorder leave, InboxService inbox, OrganizationRepository orgs, AuditService audit,
                      ApplicationEventPublisher events) {
        this.devices = devices;
        this.deviceUsers = deviceUsers;
        this.unmapped = unmapped;
        this.corrections = corrections;
        this.remotes = remotes;
        this.punches = punches;
        this.notices = notices;
        this.closedPeriods = closedPeriods;
        this.snapshots = snapshots;
        this.attendance = attendance;
        this.employeeService = employeeService;
        this.employees = employees;
        this.imports = imports;
        this.leave = leave;
        this.inbox = inbox;
        this.orgs = orgs;
        this.audit = audit;
        this.events = events;
    }

    /** Applied corrections (latest wins) and approved remote days, per person and date. */
    Map<UUID, Map<LocalDate, Overlay>> overlays(Collection<UUID> ids, LocalDate from, LocalDate to) {
        Map<UUID, Map<LocalDate, Overlay>> out = new HashMap<>();
        if (ids.isEmpty()) return out;
        for (Remote r : remotes.inRange(ids, from, to)) {
            if ("APPROVED".equals(r.status)) out.computeIfAbsent(r.employeeId, k -> new HashMap<>()).put(r.date, new Overlay(null, null, null, true));
        }
        for (Correction c : corrections.applied(ids, from, to)) {
            out.computeIfAbsent(c.employeeId, k -> new HashMap<>()).put(c.date,
                    new Overlay(c.statusOverride == null ? null : DayStatus.valueOf(c.statusOverride), c.firstIn, c.lastOut, false));
        }
        return out;
    }

    // ---------- Devices and bulk punches ----------

    @Transactional(readOnly = true)
    List<DeviceResponse> listDevices() {
        return devices.findAllByOrderByName().stream().map(this::device).toList();
    }

    @Transactional
    DeviceResponse createDevice(DeviceInput in) {
        Device d = new Device();
        d.name = in.name().trim();
        d.serial = in.serial().trim();
        d.locationId = in.locationId();
        devices.saveAndFlush(d);
        audit.record("device.create", "device", d.getId(), d.serial);
        return device(d);
    }

    /** Maps device user ids to employees; any punches held for them are filed now (AT-06). */
    @Transactional
    DeviceResponse mapUsers(UUID deviceId, List<MapEntry> entries) {
        Device d = TenantEntity.owned(devices.findById(deviceId), "Device");
        Map<String, DeviceUser> existing = deviceUsers.findByDeviceId(d.getId()).stream().collect(Collectors.toMap(u -> u.deviceUserId, u -> u));
        for (MapEntry e : entries) {
            employeeService.require(e.employeeId());
            DeviceUser u = existing.getOrDefault(e.deviceUserId(), new DeviceUser());
            u.deviceId = d.getId();
            u.deviceUserId = e.deviceUserId();
            u.employeeId = e.employeeId();
            deviceUsers.save(u);
            for (Unmapped p : unmapped.findByDeviceIdAndDeviceUserId(d.getId(), e.deviceUserId())) {
                savePunch(e.employeeId(), p.ts, p.direction, "DEVICE", d.getId());
                unmapped.delete(p);
            }
        }
        audit.record("device.map_users", "device", d.getId(), entries.size() + " users");
        return device(d);
    }

    /** AT-06/AT-07: up to 1,000 per call, deduplicated, future punches refused, unknown users held. */
    @Transactional
    BulkResult bulk(BulkRequest in) {
        CurrentUser u = CurrentUser.get();
        if (u.kind() != CurrentUser.Kind.DEVICE) throw ApiException.forbidden();
        Device d = devices.findBySerial(in.deviceSerial()).orElseThrow(() -> ApiException.notFound("Device " + in.deviceSerial()));
        Map<String, UUID> map = deviceUsers.findByDeviceId(d.getId()).stream().collect(Collectors.toMap(x -> x.deviceUserId, x -> x.employeeId));
        Map<String, UUID> byNumber = employees.findAll().stream().collect(Collectors.toMap(e -> e.getEmployeeNumber().toUpperCase(), Employee::getId, (a, b) -> a));
        int accepted = 0, duplicates = 0, held = 0;
        List<Rejected> rejected = new ArrayList<>();
        Instant limit = Instant.now().plus(FUTURE);
        for (int i = 0; i < in.punches().size(); i++) {
            BulkPunch p = in.punches().get(i);
            if (p.ts().isAfter(limit)) {
                rejected.add(new Rejected(i, "FUTURE_PUNCH"));
                continue;
            }
            UUID employee = p.deviceUserId() != null ? map.get(p.deviceUserId())
                    : p.employeeNumber() != null ? byNumber.get(p.employeeNumber().toUpperCase()) : null;
            if (employee == null) {
                if (p.deviceUserId() == null) {
                    rejected.add(new Rejected(i, "UNKNOWN_EMPLOYEE"));
                } else if (unmapped.existsByDeviceIdAndDeviceUserIdAndTs(d.getId(), p.deviceUserId(), p.ts())) {
                    duplicates++;
                } else {
                    Unmapped h = new Unmapped();
                    h.deviceId = d.getId();
                    h.deviceUserId = p.deviceUserId();
                    h.ts = p.ts();
                    h.direction = p.direction();
                    unmapped.save(h);
                    held++;
                }
                continue;
            }
            if (savePunch(employee, p.ts(), p.direction(), "DEVICE", d.getId())) accepted++;
            else duplicates++;
        }
        return new BulkResult(accepted, duplicates, held, rejected);
    }

    /** False when the same punch is already stored (unique on employee, time and source). */
    private boolean savePunch(UUID employeeId, Instant ts, String direction, String source, UUID deviceId) {
        if (punches.existsByEmployeeIdAndTsAndSource(employeeId, ts, source)) return false;
        Punch p = new Punch();
        p.employeeId = employeeId;
        p.ts = ts;
        p.direction = direction;
        p.source = source;
        p.deviceId = deviceId;
        punches.save(p);
        return true;
    }

    private DeviceResponse device(Device d) {
        return new DeviceResponse(d.getId(), d.name, d.serial, d.locationId, deviceUsers.findByDeviceId(d.getId()).stream()
                .map(x -> new MapEntry(x.deviceUserId, x.employeeId)).toList());
    }

    // ---------- CSV import (AT-25) ----------

    /** Columns: employee number, date (YYYY-MM-DD), time in, time out (HH:mm). Quoted fields are fine. */
    @Transactional
    ImportPreview importCsv(byte[] bytes) {
        if (bytes.length > 5L * 1024 * 1024) throw new ApiException(HttpStatus.CONTENT_TOO_LARGE, "FILE_TOO_LARGE", "At most 5 MB");
        List<List<String>> lines = parseCsv(new String(bytes, StandardCharsets.UTF_8).replace("﻿", ""));
        if (lines.size() > 5001) throw ApiException.unprocessable("BAD_FILE", "At most 5,000 rows");
        Map<String, Employee> byNumber = employees.findAll().stream().collect(Collectors.toMap(e -> e.getEmployeeNumber().toUpperCase(), e -> e, (a, b) -> a));
        List<ImportRow> rows = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            List<String> f = lines.get(i);
            if (f.stream().allMatch(String::isBlank)) continue;
            if (i == 0 && f.getFirst().toLowerCase().contains("employee")) continue; // header
            List<String> errors = new ArrayList<>();
            String number = f.isEmpty() ? "" : f.get(0).trim();
            Employee e = byNumber.get(number.toUpperCase());
            if (e == null) errors.add("Unknown employee number " + number);
            LocalDate date = null;
            LocalTime in = null, out = null;
            try {
                date = LocalDate.parse(f.size() > 1 ? f.get(1).trim() : "");
            } catch (DateTimeParseException ex) {
                errors.add("Date must be YYYY-MM-DD");
            }
            try {
                if (f.size() > 2 && !f.get(2).isBlank()) in = LocalTime.parse(pad(f.get(2).trim()));
                if (f.size() > 3 && !f.get(3).isBlank()) out = LocalTime.parse(pad(f.get(3).trim()));
            } catch (DateTimeParseException ex) {
                errors.add("Times must be HH:mm");
            }
            if (in == null) errors.add("Time in is required");
            if (in != null && out != null && !out.isAfter(in)) errors.add("Time out must be after time in (night shifts aren't supported)");
            rows.add(new ImportRow(i + 1, number, e == null ? null : e.getId(), e == null ? null : e.displayName(), date, in, out,
                    errors.isEmpty() ? "OK" : "ERROR", errors));
        }
        ImportRecord rec = new ImportRecord();
        rec.kind = "ATTENDANCE";
        rec.createdBy = CurrentUser.get().userId();
        rec.payload = Json.write(rows);
        imports.save(rec);
        return preview(rec, rows, null);
    }

    @Transactional
    ImportPreview commitImport(UUID id) {
        ImportRecord rec = imports.findInOrg(id).filter(r -> "ATTENDANCE".equals(r.kind)).orElseThrow(() -> ApiException.notFound("Import"));
        if (!"PREVIEW".equals(rec.status) || rec.expired()) throw ApiException.conflict("INVALID_TRANSITION", "This import can't be committed");
        Organization org = orgs.require(CurrentUser.get().orgId());
        List<ImportRow> rows = Json.read(rec.payload, new tools.jackson.core.type.TypeReference<List<ImportRow>>() {
        });
        int punchesAdded = 0, duplicates = 0;
        for (ImportRow r : rows) {
            if (!"OK".equals(r.status())) continue;
            if (savePunch(r.employeeId(), LocalDateTime.of(r.date(), r.timeIn()).atZone(org.zone()).toInstant(), "IN", "IMPORT", null)) punchesAdded++;
            else duplicates++;
            if (r.timeOut() != null) {
                if (savePunch(r.employeeId(), LocalDateTime.of(r.date(), r.timeOut()).atZone(org.zone()).toInstant(), "OUT", "IMPORT", null)) punchesAdded++;
                else duplicates++;
            }
        }
        rec.status = "COMMITTED";
        rec.committedAt = Instant.now();
        audit.record("attendance.import", "import", rec.getId(), punchesAdded + " punches");
        return preview(rec, rows, Map.of("punchesAdded", punchesAdded, "duplicates", duplicates));
    }

    private static ImportPreview preview(ImportRecord rec, List<ImportRow> rows, Map<String, Object> result) {
        int ok = (int) rows.stream().filter(r -> "OK".equals(r.status())).count();
        return new ImportPreview(rec.getId(), rec.status, ok, rows.size() - ok, rows, result);
    }

    private static String pad(String t) {
        return t.length() == 4 ? "0" + t : t.length() > 5 ? t.substring(0, 5) : t;
    }

    /** Minimal RFC 4180: quotes, doubled quotes, commas and newlines inside quotes. */
    static List<List<String>> parseCsv(String text) {
        List<List<String>> out = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < text.length() && text.charAt(i + 1) == '"') {
                    field.append('"');
                    i++;
                } else if (c == '"') {
                    quoted = false;
                } else {
                    field.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                row.add(field.toString());
                field.setLength(0);
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                row.add(field.toString());
                field.setLength(0);
                out.add(row);
                row = new ArrayList<>();
            } else {
                field.append(c);
            }
        }
        if (field.length() > 0 || !row.isEmpty()) {
            row.add(field.toString());
            out.add(row);
        }
        return out;
    }

    // ---------- Corrections ----------

    /** HR corrects a day directly. In a closed month only Org Admin, and the stored totals follow (AT-22). */
    @Transactional
    CorrectionResponse correct(UUID employeeId, LocalDate date, CorrectionInput in) {
        CurrentUser u = CurrentUser.get();
        if (u.isSelf(employeeId)) throw ApiException.selfAction();
        Employee e = employeeService.require(employeeId);
        validate(in);
        YearMonth month = YearMonth.from(date);
        boolean closed = closedPeriods.findByPeriod(month.toString()).isPresent();
        if (closed && !u.isAdmin()) throw ApiException.conflict("MONTH_CLOSED", month + " is closed. Only an Org Admin can correct it");
        Correction c = newCorrection(e.getId(), date, in, "APPLIED");
        c.decidedBy = u.userId();
        c.decidedAt = Instant.now();
        corrections.saveAndFlush(c);
        audit.record("attendance.correct", "employee", e.getId(), date + ": " + in.reason());
        if (closed) refreshSnapshot(e, month);
        return response(c, e);
    }

    /** A manager for a report, or the person themselves, asks HR to fix a day. */
    @Transactional
    CorrectionResponse propose(UUID employeeId, LocalDate date, CorrectionInput in) {
        CurrentUser u = CurrentUser.get();
        Employee e = employeeService.require(employeeId);
        if (!u.isSelf(employeeId) && !EmployeeService.isDirectReport(e, u) && !u.isHr()) throw ApiException.notFound("Employee");
        validate(in);
        Correction c = corrections.save(newCorrection(e.getId(), date, in, "PROPOSED"));
        inbox.task(NewTask.forRole("HR", TaskType.APPROVAL, "Attendance correction for " + e.displayName() + " on " + date,
                "/attendance/corrections", "attendance_correction", c.getId(), e.getId()));
        return response(c, e);
    }

    @Transactional(readOnly = true)
    List<CorrectionResponse> listCorrections(String state) {
        List<Correction> list = corrections.findByStateOrderByCreatedAt(state == null ? "PROPOSED" : state);
        Map<UUID, Employee> people = people(list.stream().map(c -> c.employeeId).toList());
        return list.stream().map(c -> response(c, people.get(c.employeeId))).toList();
    }

    @Transactional
    CorrectionResponse decideCorrection(UUID id, boolean approve) {
        CurrentUser u = CurrentUser.get();
        Correction c = corrections.findInOrg(id).orElseThrow(() -> ApiException.notFound("Correction"));
        if (u.isSelf(c.employeeId)) throw ApiException.selfAction();
        if (!"PROPOSED".equals(c.state)) throw ApiException.conflict("ALREADY_DECIDED", "Already decided");
        YearMonth month = YearMonth.from(c.date);
        boolean closed = closedPeriods.findByPeriod(month.toString()).isPresent();
        if (approve && closed && !u.isAdmin()) throw ApiException.conflict("MONTH_CLOSED", month + " is closed. Only an Org Admin can correct it");
        c.state = approve ? "APPLIED" : "REJECTED";
        c.decidedBy = u.userId();
        c.decidedAt = Instant.now();
        inbox.completeTasks("attendance_correction", c.getId());
        Employee e = employeeService.require(c.employeeId);
        corrections.flush();
        if (approve && closed) refreshSnapshot(e, month);
        audit.record(approve ? "attendance.correction_approve" : "attendance.correction_reject", "employee", e.getId(), c.date.toString());
        return response(c, e);
    }

    private void refreshSnapshot(Employee e, YearMonth month) {
        Organization org = orgs.require(CurrentUser.get().orgId());
        MonthSummary m = attendance.summarize(List.of(e), month, org).get(e.getId());
        snapshots.findByPeriod(month.toString()).stream().filter(s -> s.employeeId.equals(e.getId())).findFirst().ifPresent(s -> {
            s.expectedDays = m.expectedDays();
            s.presentDays = m.presentDays();
            s.absentWithNotice = m.absentWithNotice();
            s.absentNoNotice = m.absentNoNotice();
            s.lateDays = m.lateDays();
            s.attendancePct = m.attendancePct();
        });
        audit.record("attendance.snapshot_update", "employee", e.getId(), month.toString());
        events.publishEvent(new Corrected(e.getId(), month));
    }

    private static void validate(CorrectionInput in) {
        if (in.status() == null && in.firstIn() == null) throw ApiException.badRequest("Give a status or a time in");
        if (in.firstIn() != null && in.lastOut() != null && !in.lastOut().isAfter(in.firstIn())) {
            throw ApiException.badRequest("Time out must be after time in");
        }
    }

    private static Correction newCorrection(UUID employeeId, LocalDate date, CorrectionInput in, String state) {
        Correction c = new Correction();
        c.employeeId = employeeId;
        c.date = date;
        c.statusOverride = in.status();
        c.firstIn = in.firstIn();
        c.lastOut = in.lastOut();
        c.reason = in.reason().trim();
        c.state = state;
        c.proposedBy = CurrentUser.get().userId();
        return c;
    }

    private static CorrectionResponse response(Correction c, Employee e) {
        return new CorrectionResponse(c.getId(), c.employeeId, e == null ? null : e.displayName(), c.date, c.statusOverride,
                c.firstIn, c.lastOut, c.reason, c.state, c.createdAt);
    }

    // ---------- Remote work ----------

    @Transactional
    RemoteResponse requestRemote(RemoteInput in) {
        Employee e = employeeService.require(CurrentUser.get().requireEmployeeId());
        Remote r = new Remote();
        r.employeeId = e.getId();
        r.date = in.date();
        r.note = in.note();
        remotes.saveAndFlush(r); // one per day
        NewTask t = e.getManagerId() != null
                ? NewTask.forPerson(e.getManagerId(), TaskType.APPROVAL, "Remote work on " + in.date() + ": " + e.displayName(), "/attendance/remote", "remote_work", r.getId(), e.getId())
                : NewTask.forRole("HR", TaskType.APPROVAL, "Remote work on " + in.date() + ": " + e.displayName(), "/attendance/remote", "remote_work", r.getId(), e.getId());
        inbox.task(t);
        return remote(r, e);
    }

    @Transactional(readOnly = true)
    List<RemoteResponse> listRemote(LocalDate from, LocalDate to) {
        List<Employee> people = employeeService.visibleEmployees(false);
        Map<UUID, Employee> byId = people.stream().collect(Collectors.toMap(Employee::getId, Function.identity()));
        if (byId.isEmpty()) return List.of();
        return remotes.inRange(byId.keySet(), from, to).stream().map(r -> remote(r, byId.get(r.employeeId))).toList();
    }

    @Transactional
    RemoteResponse decideRemote(UUID id, boolean approve) {
        CurrentUser u = CurrentUser.get();
        Remote r = remotes.findInOrg(id).orElseThrow(() -> ApiException.notFound("Request"));
        Employee e = employeeService.require(r.employeeId);
        if (u.isSelf(e.getId())) throw ApiException.selfAction();
        if (!u.isHr() && !EmployeeService.isDirectReport(e, u)) throw ApiException.notFound("Request");
        if (!"PENDING".equals(r.status)) throw ApiException.conflict("ALREADY_DECIDED", "Already decided");
        r.status = approve ? "APPROVED" : "REJECTED";
        r.decidedBy = u.userId();
        r.decidedAt = Instant.now();
        inbox.completeTasks("remote_work", r.getId());
        inbox.notify(e.getId(), Event.GENERAL, "Remote work on " + r.date + " was " + r.status.toLowerCase(), null, "/attendance/remote");
        return remote(r, e);
    }

    private static RemoteResponse remote(Remote r, Employee e) {
        return new RemoteResponse(r.getId(), r.employeeId, e == null ? null : e.displayName(), r.date, r.note, r.status);
    }

    // ---------- Absence notices ----------

    /** HR accepts a late notice as "with notice", with a reason (spec 6.3). */
    @Transactional
    void reclassify(UUID noticeId, String reason) {
        AbsenceNotice n = TenantEntity.owned(notices.findById(noticeId), "Notice");
        if (CurrentUser.get().isSelf(n.employeeId)) throw ApiException.selfAction();
        n.reclassifiedReason = reason.trim();
        audit.record("absence_notice.reclassify", "employee", n.employeeId, n.date + ": " + reason);
    }

    /** HR turns a notice into approved leave (e.g. sick leave), which deducts from the balance. */
    @Transactional
    Map<String, UUID> convert(UUID noticeId, ConvertInput in) {
        AbsenceNotice n = TenantEntity.owned(notices.findById(noticeId), "Notice");
        if (n.convertedRequestId != null) throw ApiException.conflict("DUPLICATE", "Already converted");
        LocalDate end = in.endDate() != null ? in.endDate() : n.date;
        UUID request = leave.recordApproved(n.employeeId, in.leaveTypeId(), n.date, end, n.reason + (n.note == null ? "" : ": " + n.note));
        n.convertedRequestId = request;
        return Map.of("leaveRequestId", request);
    }

    // ---------- Grid and exceptions ----------

    @Transactional(readOnly = true)
    List<GridRow> grid(YearMonth period, UUID departmentId) {
        Organization org = orgs.require(CurrentUser.get().orgId());
        List<Employee> people = employeeService.visibleEmployees(false).stream()
                .filter(e -> departmentId == null || departmentId.equals(e.getDepartmentId())).toList();
        Map<UUID, List<DayResult>> days = attendance.computeDays(people, period.atDay(1), period.atEndOfMonth(), org);
        return people.stream().map(e -> {
            List<DayResult> d = days.get(e.getId());
            return new GridRow(e.getId(), e.displayName(), e.getDepartmentId(), d.stream().map(DayResult::status).toList(), AttendanceRules.summarize(d));
        }).toList();
    }

    /** AT-23: missing clock-outs, absences without notice, late streaks of 4+, unmapped device punches. */
    @Transactional(readOnly = true)
    List<ExceptionItem> exceptions(YearMonth period) {
        Organization org = orgs.require(CurrentUser.get().orgId());
        List<Employee> people = employeeService.visibleEmployees(false);
        Map<UUID, List<DayResult>> days = attendance.computeDays(people, period.atDay(1), period.atEndOfMonth(), org);
        List<ExceptionItem> out = new ArrayList<>();
        for (Employee e : people) {
            int streak = 0, longest = 0;
            for (DayResult d : days.get(e.getId())) {
                if (d.missingOut()) out.add(new ExceptionItem("MISSING_CLOCK_OUT", e.getId(), e.displayName(), d.date(), null, null));
                if (d.status() == DayStatus.ABSENT_NO_NOTICE) out.add(new ExceptionItem("ABSENT_NO_NOTICE", e.getId(), e.displayName(), d.date(), null, null));
                if (d.late()) longest = Math.max(longest, ++streak);
                else if (d.status() == DayStatus.PRESENT || d.status() == DayStatus.HALF_DAY) streak = 0;
            }
            if (longest >= 4) out.add(new ExceptionItem("LATE_STREAK", e.getId(), e.displayName(), null, longest, longest + " late days in a row"));
        }
        long held = unmapped.countByTsBetween(period.atDay(1).atStartOfDay(org.zone()).toInstant(),
                period.plusMonths(1).atDay(1).atStartOfDay(org.zone()).toInstant());
        if (held > 0) out.add(new ExceptionItem("UNMAPPED_PUNCHES", null, null, null, (int) held, "Device punches waiting for a user mapping"));
        return out;
    }

    private Map<UUID, Employee> people(Collection<UUID> ids) {
        if (ids.isEmpty()) return Map.of();
        return employees.findByIdIn(Set.copyOf(ids)).stream().collect(Collectors.toMap(Employee::getId, Function.identity()));
    }
}
