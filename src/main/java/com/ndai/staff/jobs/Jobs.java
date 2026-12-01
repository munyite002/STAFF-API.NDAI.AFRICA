package com.ndai.staff.jobs;

import com.ndai.staff.common.SystemContext;
import com.ndai.staff.contract.ContractService;
import com.ndai.staff.discipline.DisciplineService;
import com.ndai.staff.inbox.Event;
import com.ndai.staff.inbox.InboxService;
import com.ndai.staff.leave.LeaveExtras;
import com.ndai.staff.org.Organization;
import com.ndai.staff.org.OrganizationRepository;
import com.ndai.staff.policy.PolicyService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Scheduled work (spec 12.1, section 18). Each job runs per org, inside that org's context (AC-10), each org in
 * its own transaction so one bad org doesn't stop the rest (JB-03). Every job is idempotent, so a missed run is
 * simply caught up by the next.
 */
// ponytail: one cron in Nairobi time for all orgs; a per-org-timezone dispatcher (JB-01) can replace this when orgs span zones.
@Component
class Jobs {

    private static final Logger log = LoggerFactory.getLogger(Jobs.class);
    private static final String ZONE = "Africa/Nairobi";

    private final OrganizationRepository orgs;
    private final LeaveExtras leaveExtras;
    private final ContractService contracts;
    private final DisciplineService discipline;
    private final PolicyService policies;
    private final InboxService inbox;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final com.ndai.staff.employee.EmployeeRepository employees;
    private final com.ndai.staff.attendance.AttendanceTotals attendance;

    Jobs(OrganizationRepository orgs, LeaveExtras leaveExtras, ContractService contracts, DisciplineService discipline,
         PolicyService policies, InboxService inbox, JdbcTemplate jdbc, TransactionTemplate tx,
         com.ndai.staff.employee.EmployeeRepository employees, com.ndai.staff.attendance.AttendanceTotals attendance) {
        this.employees = employees;
        this.attendance = attendance;
        this.orgs = orgs;
        this.leaveExtras = leaveExtras;
        this.contracts = contracts;
        this.discipline = discipline;
        this.policies = policies;
        this.inbox = inbox;
        this.jdbc = jdbc;
        this.tx = tx;
    }

    /** Leave rollover on 1 January and carried-day expiry (LV-07). Daily, idempotent. */
    @Scheduled(cron = "0 30 0 * * *", zone = ZONE)
    void leaveYearEnd() {
        forEachOrg("leave-year-end", org -> leaveExtras.yearEnd());
    }

    @Scheduled(cron = "0 0 1 * * *", zone = ZONE)
    void warningExpiry() {
        forEachOrg("warning-expiry", org -> discipline.expireWarnings());
    }

    /** Probation 14/7/1, contracts 60/30/7, documents 30/7 days ahead. */
    @Scheduled(cron = "0 0 7 * * *", zone = ZONE)
    void morningReminders() {
        forEachOrg("probation", org -> contracts.probationReminders());
        forEachOrg("contracts-and-documents", org -> {
            LocalDate today = org.today();
            List<UUID> hr = hrPeople(org.getId());
            for (int days : List.of(60, 30, 7)) {
                jdbc.queryForList("select employee_id from contracts where organization_id = ? and is_current and end_date = ?",
                        UUID.class, org.getId(), today.plusDays(days)).forEach(id ->
                        inbox.notify(hr, Event.GENERAL, "A contract ends in " + days + " days", null, "/people/" + id));
            }
            for (int days : List.of(30, 7)) {
                jdbc.queryForList("select employee_id from employee_documents where organization_id = ? and deleted_at is null and expiry_date = ?",
                        UUID.class, org.getId(), today.plusDays(days)).forEach(id -> {
                    inbox.notify(hr, Event.GENERAL, "A document expires in " + days + " days", null, "/people/" + id + "/documents");
                    inbox.notify(id, Event.GENERAL, "One of your documents expires in " + days + " days", null, "/me/documents");
                });
            }
        });
    }

    @Scheduled(cron = "0 30 7 * * *", zone = ZONE)
    void birthdays() {
        forEachOrg("birthdays", org -> {
            if (!org.isBirthdayPosts()) return;
            LocalDate today = org.today();
            jdbc.queryForList("""
                    select id from employees where organization_id = ? and deleted_at is null and status not in ('EXITED','ONBOARDING')
                      and show_birthday and to_char(date_of_birth, 'MM-DD') = ?""", UUID.class, org.getId(),
                    "%02d-%02d".formatted(today.getMonthValue(), today.getDayOfMonth()))
                    .forEach(id -> inbox.notify(id, Event.GENERAL, "Happy birthday from everyone at " + org.getName() + "!", null, "/"));
        });
    }

    @Scheduled(cron = "0 0 8 * * *", zone = ZONE)
    void dailyFollowUps() {
        forEachOrg("pip-reminders", org -> discipline.pipReminders());
        forEachOrg("review-reminders", org -> jdbc.queryForList("""
                        select r.reviewer_id from reviews r join review_cycles c on c.id = r.cycle_id
                        where r.organization_id = ? and r.status = 'DRAFT' and r.reviewer_id is not null and c.due_date = ?""",
                UUID.class, org.getId(), org.today().plusDays(2)).stream().distinct()
                .forEach(id -> inbox.notify(id, Event.GENERAL, "Reviews are due in 2 days", null, "/reviews")));
    }

    @Scheduled(cron = "0 0 9 * * *", zone = ZONE)
    void policyReminders() {
        forEachOrg("policy-reminders", org -> policies.dailyReminders());
    }

    /** People still clocked in at 19:00. */
    @Scheduled(cron = "0 0 19 * * *", zone = ZONE)
    void missingClockOut() {
        forEachOrg("missing-clock-out", org -> {
            Instant dayStart = org.today().atStartOfDay(org.zone()).toInstant();
            jdbc.queryForList("""
                    select p.employee_id from attendance_punches p
                    where p.organization_id = ? and p.ts >= ? and p.ts = (select max(q.ts) from attendance_punches q where q.employee_id = p.employee_id)
                      and p.direction = 'IN'""", UUID.class, org.getId(), java.sql.Timestamp.from(dayStart))
                    .forEach(id -> inbox.notify(id, Event.GENERAL, "You're still clocked in. Clock out, or ask for a fix", null, "/attendance"));
        });
    }

    /** Spec 6.5: 3 or more absences without notice in a month alerts HR and the manager, once per person and month. */
    @Scheduled(cron = "0 45 23 * * *", zone = ZONE)
    void absenceThreshold() {
        forEachOrg("absence-threshold", org -> {
            YearMonth m = YearMonth.from(org.today());
            var people = employees.findAll().stream().filter(e -> e.getStatus().isEmployed()).toList();
            var totals = attendance.forRange(people, m.atDay(1), org.today());
            List<UUID> hr = hrPeople(org.getId());
            Instant monthStart = m.atDay(1).atStartOfDay(org.zone()).toInstant();
            for (var e : people) {
                if (totals.get(e.getId()).absentNoNotice() < 3) continue;
                String link = "/people/" + e.getId() + "/attendance?period=" + m;
                List<UUID> told = new java.util.ArrayList<>(hr);
                if (e.getManagerId() != null) told.add(e.getManagerId());
                for (UUID id : told) {
                    if (!inbox.notifiedSince(id, Event.GENERAL, link, monthStart)) {
                        inbox.notify(id, Event.GENERAL, e.displayName() + " has 3 or more absences without notice this month", null, link);
                    }
                }
            }
        });
    }

    /** Pending approvals: remind after 48 hours (once a day), escalate to HR after 5 days. */
    @Scheduled(cron = "0 0 */6 * * *", zone = ZONE)
    void staleApprovals() {
        forEachOrg("stale-approvals", org -> {
            Instant now = Instant.now();
            for (Map<String, Object> t : jdbc.queryForList("""
                    select id, assignee_id, link, title, created_at, resource_type, resource_id, subject_id from tasks
                    where organization_id = ? and type = 'APPROVAL' and done_at is null and assignee_id is not null and created_at < ?""",
                    org.getId(), java.sql.Timestamp.from(now.minus(Duration.ofHours(48))))) {
                UUID assignee = (UUID) t.get("assignee_id");
                String link = (String) t.get("link");
                if (!inbox.notifiedSince(assignee, Event.GENERAL, link, now.minus(Duration.ofHours(23)))) {
                    inbox.notify(assignee, Event.GENERAL, "Waiting for your decision: " + t.get("title"), null, link);
                }
                Instant created = ((java.sql.Timestamp) t.get("created_at")).toInstant();
                Integer escalated = jdbc.queryForObject("select count(*) from tasks where organization_id = ? and assignee_role = 'HR' and resource_type = ? and resource_id = ? and done_at is null",
                        Integer.class, org.getId(), t.get("resource_type"), t.get("resource_id"));
                if (created.isBefore(now.minus(Duration.ofDays(5))) && escalated != null && escalated == 0) {
                    inbox.task(InboxService.NewTask.forRole("HR", com.ndai.staff.inbox.TaskType.APPROVAL,
                            "Escalated (5 days): " + t.get("title"), link, (String) t.get("resource_type"), (UUID) t.get("resource_id"),
                            (UUID) t.get("subject_id")));
                }
            }
        });
    }

    // ---------- Internals ----------

    private void forEachOrg(String job, Consumer<Organization> work) {
        for (Organization org : orgs.findAll()) {
            try {
                SystemContext.runAs(org.getId(), () -> tx.executeWithoutResult(s -> work.accept(org)));
            } catch (RuntimeException e) {
                log.error("Job {} failed for org={}", job, org.getId(), e);
            }
        }
    }

    private List<UUID> hrPeople(UUID orgId) {
        return jdbc.queryForList("""
                select employee_id from memberships where organization_id = ? and active and employee_id is not null
                  and (roles @> array['HR']::text[] or roles @> array['ORG_ADMIN']::text[])""", UUID.class, orgId);
    }
}
