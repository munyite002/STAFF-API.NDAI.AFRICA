package com.ndai.staff.org;

import com.ndai.staff.audit.AuditService;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.TenantEntity;
import com.ndai.staff.security.CurrentUser;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Work schedules, effective-dated per employee (OR-04). Without an assignment, the org's default schedule applies.
 * Leave day counts and attendance classification ask here for the schedule in force on each day.
 */
@Service
public class ScheduleService {

    @Entity(name = "WorkSchedule")
    @Table(name = "work_schedules")
    static class WorkSchedule extends TenantEntity {
        @Column(nullable = false)
        String name;
        @Column(name = "work_days", nullable = false)
        String workDays;
        @Column(name = "start_time", nullable = false)
        LocalTime startTime;
        @Column(name = "end_time", nullable = false)
        LocalTime endTime;
        @Column(name = "grace_minutes", nullable = false)
        int graceMinutes;
        @Column(name = "half_day_minutes", nullable = false)
        int halfDayMinutes;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    @Entity(name = "EmployeeSchedule")
    @Table(name = "employee_schedules")
    static class Assignment extends TenantEntity {
        @Column(name = "employee_id", nullable = false)
        UUID employeeId;
        @Column(name = "schedule_id", nullable = false)
        UUID scheduleId;
        @Column(name = "effective_from", nullable = false)
        LocalDate effectiveFrom;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    interface ScheduleRepo extends JpaRepository<WorkSchedule, UUID> {
        List<WorkSchedule> findAllByOrderByName();
    }

    interface AssignmentRepo extends JpaRepository<Assignment, UUID> {
        List<Assignment> findByEmployeeIdOrderByEffectiveFrom(UUID employeeId);

        List<Assignment> findByEmployeeIdIn(Collection<UUID> employeeIds);

        boolean existsByScheduleId(UUID scheduleId);
    }

    /** The schedule in force on a day. */
    public record Schedule(Set<DayOfWeek> workDays, LocalTime start, LocalTime end, int graceMinutes, int halfDayMinutes) {
        public boolean works(LocalDate d) {
            return workDays.contains(d.getDayOfWeek());
        }
    }

    record ScheduleInput(@NotBlank @Size(max = 80) String name, @NotEmpty Set<DayOfWeek> workDays, @NotNull LocalTime startTime,
                         @NotNull LocalTime endTime, @Min(0) @Max(120) int graceMinutes, @Min(30) @Max(720) int halfDayMinutes) {
    }

    record ScheduleResponse(UUID id, String name, Set<DayOfWeek> workDays, LocalTime startTime, LocalTime endTime,
                            int graceMinutes, int halfDayMinutes) {
    }

    record AssignInput(@NotNull UUID scheduleId, @NotNull LocalDate effectiveFrom) {
    }

    record AssignmentResponse(UUID scheduleId, String scheduleName, LocalDate effectiveFrom) {
    }

    private final ScheduleRepo schedules;
    private final AssignmentRepo assignments;
    private final OrganizationRepository orgs;
    private final AuditService audit;

    ScheduleService(ScheduleRepo schedules, AssignmentRepo assignments, OrganizationRepository orgs, AuditService audit) {
        this.schedules = schedules;
        this.assignments = assignments;
        this.orgs = orgs;
        this.audit = audit;
    }

    /** Schedule lookups for many people in one go (no query per person or day). */
    public Map<UUID, Function<LocalDate, Schedule>> forEmployees(Collection<UUID> employeeIds) {
        Organization org = orgs.require(CurrentUser.get().orgId());
        Schedule fallback = new Schedule(org.workDaySet(), org.getWorkStart(), org.getWorkEnd(), org.getGraceMinutes(), org.getHalfDayMinutes());
        Map<UUID, Schedule> byId = schedules.findAll().stream().collect(Collectors.toMap(TenantEntity::getId, ScheduleService::schedule));
        Map<UUID, List<Assignment>> byEmployee = employeeIds.isEmpty() ? Map.of()
                : assignments.findByEmployeeIdIn(employeeIds).stream().collect(Collectors.groupingBy(a -> a.employeeId));
        Map<UUID, Function<LocalDate, Schedule>> out = new HashMap<>();
        for (UUID id : employeeIds) {
            List<Assignment> list = byEmployee.getOrDefault(id, List.of()).stream()
                    .sorted(Comparator.comparing((Assignment a) -> a.effectiveFrom).reversed()).toList();
            out.put(id, date -> list.stream().filter(a -> !a.effectiveFrom.isAfter(date)).findFirst()
                    .map(a -> byId.getOrDefault(a.scheduleId, fallback)).orElse(fallback));
        }
        return out;
    }

    public Function<LocalDate, Schedule> forEmployee(UUID employeeId) {
        return forEmployees(List.of(employeeId)).get(employeeId);
    }

    @Transactional(readOnly = true)
    List<ScheduleResponse> list() {
        return schedules.findAllByOrderByName().stream().map(ScheduleService::response).toList();
    }

    @Transactional
    ScheduleResponse save(UUID id, ScheduleInput in) {
        if (!in.endTime().isAfter(in.startTime())) throw ApiException.badRequest("endTime must be after startTime");
        WorkSchedule s = id == null ? new WorkSchedule() : TenantEntity.owned(schedules.findById(id), "Schedule");
        if (id != null && assignments.existsByScheduleId(id)) {
            // OR-04: a schedule in use is never changed under past days; make a new one and assign it from a date.
            throw ApiException.conflict("INVALID_TRANSITION", "This schedule is assigned to people. Create a new schedule and assign it from a date");
        }
        s.name = in.name().trim();
        s.workDays = in.workDays().stream().sorted().map(DayOfWeek::name).collect(Collectors.joining(","));
        s.startTime = in.startTime();
        s.endTime = in.endTime();
        s.graceMinutes = in.graceMinutes();
        s.halfDayMinutes = in.halfDayMinutes();
        schedules.save(s);
        audit.record("schedule.save", "schedule", s.getId(), s.name);
        return response(s);
    }

    /** OR-03: in use is refused. */
    @Transactional
    void delete(UUID id) {
        WorkSchedule s = TenantEntity.owned(schedules.findById(id), "Schedule");
        if (assignments.existsByScheduleId(id)) throw ApiException.conflict("DUPLICATE", "This schedule is still in use");
        schedules.delete(s);
    }

    /** From a date that hasn't been classified yet (today or later), so history never changes. */
    @Transactional
    List<AssignmentResponse> assign(UUID employeeId, AssignInput in) {
        Organization org = orgs.require(CurrentUser.get().orgId());
        if (in.effectiveFrom().isBefore(org.today())) throw ApiException.badRequest("A schedule change starts today or later");
        WorkSchedule s = TenantEntity.owned(schedules.findById(in.scheduleId()), "Schedule");
        assignments.findByEmployeeIdOrderByEffectiveFrom(employeeId).stream()
                .filter(a -> a.effectiveFrom.equals(in.effectiveFrom())).forEach(assignments::delete);
        assignments.flush();
        Assignment a = new Assignment();
        a.employeeId = employeeId;
        a.scheduleId = s.getId();
        a.effectiveFrom = in.effectiveFrom();
        assignments.save(a);
        audit.record("schedule.assign", "employee", employeeId, s.name + " from " + in.effectiveFrom());
        return history(employeeId);
    }

    @Transactional(readOnly = true)
    List<AssignmentResponse> history(UUID employeeId) {
        Map<UUID, String> names = schedules.findAll().stream().collect(Collectors.toMap(TenantEntity::getId, s -> s.name));
        return assignments.findByEmployeeIdOrderByEffectiveFrom(employeeId).stream()
                .map(a -> new AssignmentResponse(a.scheduleId, names.get(a.scheduleId), a.effectiveFrom)).toList();
    }

    private static Schedule schedule(WorkSchedule s) {
        Set<DayOfWeek> days = Arrays.stream(s.workDays.split(",")).map(DayOfWeek::valueOf)
                .collect(Collectors.toCollection(() -> EnumSet.noneOf(DayOfWeek.class)));
        return new Schedule(days, s.startTime, s.endTime, s.graceMinutes, s.halfDayMinutes);
    }

    private static ScheduleResponse response(WorkSchedule s) {
        Schedule x = schedule(s);
        return new ScheduleResponse(s.getId(), s.name, x.workDays(), s.startTime, s.endTime, s.graceMinutes, s.halfDayMinutes);
    }
}
