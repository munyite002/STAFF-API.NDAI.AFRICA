package com.ndai.staff.company;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ndai.staff.audit.AuditService;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.TenantEntity;
import com.ndai.staff.employee.Employee;
import com.ndai.staff.employee.EmployeeDtos.DirectoryCard;
import com.ndai.staff.employee.EmployeeRepository;
import com.ndai.staff.employee.EmployeeService;
import com.ndai.staff.employee.EmployeeStatus;
import com.ndai.staff.leave.LeaveCalendar;
import com.ndai.staff.org.Holiday;
import com.ndai.staff.org.OrgRepositories.HolidayRepository;
import com.ndai.staff.org.OrganizationRepository;
import com.ndai.staff.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDate;
import java.time.MonthDay;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Announcements, company events, the layered calendar, celebrations and people search (spec 8.4, section 15). */
@Tag(name = "company")
@RestController
@RequestMapping("/api/v1")
class CompanyController {

    private static final String HR = "hasAnyRole('ORG_ADMIN','HR')";

    @Entity(name = "Announcement")
    @Table(name = "announcements")
    static class Announcement extends TenantEntity {
        @Column(nullable = false)
        String title;
        @Column(nullable = false)
        String body;
        @Column(name = "department_ids")
        String departmentIds;
        @Column(nullable = false)
        boolean pinned;
        @Column(name = "publish_at", nullable = false)
        Instant publishAt = Instant.now();
        @Column(name = "expire_at")
        Instant expireAt;
        @Column(name = "require_read", nullable = false)
        boolean requireRead;
        @Column(name = "created_by")
        UUID createdBy;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();

        List<UUID> departments() {
            return departmentIds == null || departmentIds.isBlank() ? List.of()
                    : Arrays.stream(departmentIds.split(",")).map(UUID::fromString).toList();
        }
    }

    @Entity(name = "AnnouncementRead")
    @Table(name = "announcement_reads")
    static class Read extends TenantEntity {
        @Column(name = "announcement_id", nullable = false)
        UUID announcementId;
        @Column(name = "employee_id", nullable = false)
        UUID employeeId;
        @Column(name = "read_at", nullable = false)
        Instant readAt = Instant.now();
    }

    @Entity(name = "CalendarEvent")
    @Table(name = "calendar_events")
    static class CalendarEvent extends TenantEntity {
        @Column(nullable = false)
        String title;
        @Column(name = "start_date", nullable = false)
        LocalDate startDate;
        @Column(name = "end_date", nullable = false)
        LocalDate endDate;
        String description;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    interface AnnouncementRepo extends JpaRepository<Announcement, UUID> {
        List<Announcement> findAllByOrderByPinnedDescPublishAtDesc();
    }

    interface ReadRepo extends JpaRepository<Read, UUID> {
        List<Read> findByEmployeeId(UUID employeeId);

        long countByAnnouncementId(UUID announcementId);
    }

    interface EventRepo extends JpaRepository<CalendarEvent, UUID> {
        @Query("select e from CalendarEvent e where e.startDate <= :to and e.endDate >= :from order by e.startDate")
        List<CalendarEvent> findInRange(LocalDate from, LocalDate to);
    }

    record AnnouncementInput(@NotBlank @Size(max = 200) String title, @NotBlank @Size(max = 20000) String body,
                             List<UUID> departmentIds, boolean pinned, Instant publishAt, Instant expireAt, boolean requireRead) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record AnnouncementResponse(UUID id, String title, String body, List<UUID> departmentIds, boolean pinned, Instant publishAt,
                                Instant expireAt, boolean requireRead, Boolean readByMe, Long readCount) {
    }

    record EventInput(@NotBlank @Size(max = 200) String title, @NotNull LocalDate startDate, LocalDate endDate,
                      @Size(max = 2000) String description) {
    }

    record EventResponse(UUID id, String title, LocalDate startDate, LocalDate endDate, String description) {
    }

    /** type: HOLIDAY, EVENT, LEAVE, BIRTHDAY, ANNIVERSARY. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record CalendarItem(String type, LocalDate date, LocalDate endDate, String title, UUID employeeId, String detail) {
    }

    private final AnnouncementRepo announcements;
    private final ReadRepo reads;
    private final EventRepo events;
    private final HolidayRepository holidays;
    private final EmployeeRepository employees;
    private final EmployeeService employeeService;
    private final LeaveCalendar leaveCalendar;
    private final OrganizationRepository orgs;
    private final AuditService audit;

    CompanyController(AnnouncementRepo announcements, ReadRepo reads, EventRepo events, HolidayRepository holidays,
                      EmployeeRepository employees, EmployeeService employeeService, LeaveCalendar leaveCalendar,
                      OrganizationRepository orgs, AuditService audit) {
        this.announcements = announcements;
        this.reads = reads;
        this.events = events;
        this.holidays = holidays;
        this.employees = employees;
        this.employeeService = employeeService;
        this.leaveCalendar = leaveCalendar;
        this.orgs = orgs;
        this.audit = audit;
    }

    // ---------- Announcements ----------
    @Operation(summary = "Announcements for me (published, not expired, my audience). HR sees all with read counts")
    @GetMapping("/announcements")
    @Transactional(readOnly = true)
    List<AnnouncementResponse> announcements() {
        CurrentUser u = CurrentUser.get();
        Employee me = u.employeeId() == null ? null : employeeService.require(u.employeeId());
        Set<UUID> myReads = me == null ? Set.of() : reads.findByEmployeeId(me.getId()).stream().map(r -> r.announcementId).collect(Collectors.toSet());
        Instant now = Instant.now();
        return announcements.findAllByOrderByPinnedDescPublishAtDesc().stream()
                .filter(a -> u.isHr() || (!a.publishAt.isAfter(now) && (a.expireAt == null || a.expireAt.isAfter(now))
                        && (a.departments().isEmpty() || (me != null && a.departments().contains(me.getDepartmentId())))))
                .map(a -> new AnnouncementResponse(a.getId(), a.title, a.body, a.departments(), a.pinned, a.publishAt, a.expireAt,
                        a.requireRead, me == null ? null : myReads.contains(a.getId()), u.isHr() ? reads.countByAnnouncementId(a.getId()) : null))
                .toList();
    }

    @PostMapping("/announcements")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(HR)
    @Transactional
    AnnouncementResponse createAnnouncement(@Valid @RequestBody AnnouncementInput in) {
        Announcement a = new Announcement();
        a.createdBy = CurrentUser.get().userId();
        apply(a, in);
        announcements.save(a);
        audit.record("announcement.create", "announcement", a.getId(), a.title);
        return new AnnouncementResponse(a.getId(), a.title, a.body, a.departments(), a.pinned, a.publishAt, a.expireAt, a.requireRead, null, 0L);
    }

    @PutMapping("/announcements/{id}")
    @PreAuthorize(HR)
    @Transactional
    AnnouncementResponse updateAnnouncement(@PathVariable UUID id, @Valid @RequestBody AnnouncementInput in) {
        Announcement a = TenantEntity.owned(announcements.findById(id), "Announcement");
        apply(a, in);
        return new AnnouncementResponse(a.getId(), a.title, a.body, a.departments(), a.pinned, a.publishAt, a.expireAt, a.requireRead,
                null, reads.countByAnnouncementId(a.getId()));
    }

    @DeleteMapping("/announcements/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize(HR)
    @Transactional
    void deleteAnnouncement(@PathVariable UUID id) {
        Announcement a = TenantEntity.owned(announcements.findById(id), "Announcement");
        reads.deleteAll(reads.findAll().stream().filter(r -> r.announcementId.equals(a.getId())).toList());
        announcements.delete(a);
    }

    @Operation(summary = "Mark an announcement read")
    @PostMapping("/announcements/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void read(@PathVariable UUID id) {
        UUID me = CurrentUser.get().requireEmployeeId();
        Announcement a = TenantEntity.owned(announcements.findById(id), "Announcement");
        if (reads.findByEmployeeId(me).stream().noneMatch(r -> r.announcementId.equals(a.getId()))) {
            Read r = new Read();
            r.announcementId = a.getId();
            r.employeeId = me;
            reads.save(r);
        }
    }

    private static void apply(Announcement a, AnnouncementInput in) {
        a.title = in.title().trim();
        a.body = in.body();
        a.departmentIds = in.departmentIds() == null || in.departmentIds().isEmpty() ? null
                : String.join(",", in.departmentIds().stream().map(UUID::toString).toList());
        a.pinned = in.pinned();
        if (in.publishAt() != null) a.publishAt = in.publishAt();
        a.expireAt = in.expireAt();
        a.requireRead = in.requireRead();
    }

    // ---------- Company events ----------
    @GetMapping("/calendar-events")
    @Transactional(readOnly = true)
    List<EventResponse> listEvents(@RequestParam LocalDate from, @RequestParam LocalDate to) {
        return events.findInRange(from, to).stream().map(CompanyController::event).toList();
    }

    @PostMapping("/calendar-events")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(HR)
    @Transactional
    EventResponse createEvent(@Valid @RequestBody EventInput in) {
        CalendarEvent e = new CalendarEvent();
        apply(e, in);
        events.save(e);
        return event(e);
    }

    @PutMapping("/calendar-events/{id}")
    @PreAuthorize(HR)
    @Transactional
    EventResponse updateEvent(@PathVariable UUID id, @Valid @RequestBody EventInput in) {
        CalendarEvent e = TenantEntity.owned(events.findById(id), "Event");
        apply(e, in);
        return event(e);
    }

    @DeleteMapping("/calendar-events/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize(HR)
    @Transactional
    void deleteEvent(@PathVariable UUID id) {
        events.delete(TenantEntity.owned(events.findById(id), "Event"));
    }

    private static void apply(CalendarEvent e, EventInput in) {
        LocalDate end = in.endDate() != null ? in.endDate() : in.startDate();
        if (end.isBefore(in.startDate())) throw ApiException.badRequest("endDate is before startDate");
        e.title = in.title().trim();
        e.startDate = in.startDate();
        e.endDate = end;
        e.description = in.description();
    }

    private static EventResponse event(CalendarEvent e) {
        return new EventResponse(e.getId(), e.title, e.startDate, e.endDate, e.description);
    }

    // ---------- Calendar and celebrations ----------
    @Operation(summary = "Company calendar. layers: holidays,events,leave,birthdays,anniversaries (default all). Max 400 days",
            description = "Leave follows the leave calendar's rules: peers see who is away, not the type (D-13).")
    @GetMapping("/calendar")
    @Transactional(readOnly = true)
    List<CalendarItem> calendar(@RequestParam LocalDate from, @RequestParam LocalDate to,
                                @RequestParam(defaultValue = "holidays,events,leave,birthdays,anniversaries") String layers) {
        if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) > 400) throw ApiException.badRequest("Range must be 0 to 400 days"); // CO-07
        Set<String> want = Set.of(layers.split(","));
        List<CalendarItem> out = new ArrayList<>();
        if (want.contains("holidays")) {
            for (Holiday h : holidays.findByDateBetweenOrderByDate(from, to)) out.add(new CalendarItem("HOLIDAY", h.getDate(), null, h.getName(), null, null));
        }
        if (want.contains("events")) {
            for (CalendarEvent e : events.findInRange(from, to)) out.add(new CalendarItem("EVENT", e.startDate, e.endDate, e.title, null, e.description));
        }
        if (want.contains("leave")) {
            leaveCalendar.entries(from, to, null).forEach(l -> out.add(new CalendarItem("LEAVE", l.startDate(), l.endDate(),
                    l.employeeName() + " away", l.employeeId(), l.leaveTypeCode())));
        }
        if (want.contains("birthdays") || want.contains("anniversaries")) {
            out.addAll(celebrations(from, to).stream()
                    .filter(c -> want.contains(c.type().equals("BIRTHDAY") ? "birthdays" : "anniversaries")).toList());
        }
        out.sort(Comparator.comparing(CalendarItem::date));
        return out;
    }

    @Operation(summary = "Birthdays (if shown) and work anniversaries (1 year and up) in a range")
    @GetMapping("/celebrations")
    @Transactional(readOnly = true)
    List<CalendarItem> celebrationList(@RequestParam LocalDate from, @RequestParam LocalDate to) {
        if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) > 400) throw ApiException.badRequest("Range must be 0 to 400 days");
        return celebrations(from, to);
    }

    @Operation(summary = "People search for the command palette (directory cards)")
    @GetMapping("/search")
    @Transactional(readOnly = true)
    List<DirectoryCard> search(@RequestParam String q) {
        String needle = q.trim().toLowerCase();
        if (needle.length() < 2) return List.of();
        return employees.findByStatusNotOrderByFirstName(EmployeeStatus.EXITED).stream()
                .filter(e -> e.getStatus() != EmployeeStatus.ONBOARDING)
                .filter(e -> e.fullName().toLowerCase().contains(needle) || e.getWorkEmail().contains(needle)
                        || (e.getPreferredName() != null && e.getPreferredName().toLowerCase().contains(needle)))
                .limit(20).map(DirectoryCard::of).toList();
    }

    /** CO-07: anniversaries start at one year; 29 February falls on 28 February in other years. */
    private List<CalendarItem> celebrations(LocalDate from, LocalDate to) {
        List<CalendarItem> out = new ArrayList<>();
        for (Employee e : employees.findByStatusNotOrderByFirstName(EmployeeStatus.EXITED)) {
            if (e.getStatus() == EmployeeStatus.ONBOARDING) continue;
            for (int year = from.getYear(); year <= to.getYear(); year++) {
                if (e.isShowBirthday() && e.getDateOfBirth() != null) {
                    LocalDate d = onYear(e.getDateOfBirth(), year);
                    if (!d.isBefore(from) && !d.isAfter(to)) out.add(new CalendarItem("BIRTHDAY", d, null, e.displayName() + "'s birthday", e.getId(), null));
                }
                int years = year - e.getStartDate().getYear();
                if (years >= 1) {
                    LocalDate d = onYear(e.getStartDate(), year);
                    if (!d.isBefore(from) && !d.isAfter(to)) {
                        out.add(new CalendarItem("ANNIVERSARY", d, null, e.displayName() + ": " + years + (years == 1 ? " year" : " years"), e.getId(), null));
                    }
                }
            }
        }
        out.sort(Comparator.comparing(CalendarItem::date));
        return out;
    }

    private static LocalDate onYear(LocalDate date, int year) {
        MonthDay md = MonthDay.from(date);
        return md.isValidYear(year) ? md.atYear(year) : LocalDate.of(year, 2, 28);
    }
}
