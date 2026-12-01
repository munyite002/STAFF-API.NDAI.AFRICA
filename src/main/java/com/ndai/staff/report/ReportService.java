package com.ndai.staff.report;

import com.ndai.staff.attendance.AttendanceTotals;
import com.ndai.staff.audit.AuditService;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.Csv;
import com.ndai.staff.common.Periods;
import com.ndai.staff.contract.Contract;
import com.ndai.staff.contract.ContractRepository;
import com.ndai.staff.employee.Employee;
import com.ndai.staff.employee.EmployeeRepository;
import com.ndai.staff.employee.EmployeeService;
import com.ndai.staff.employee.EmployeeStatus;
import com.ndai.staff.leave.LeaveBalances;
import com.ndai.staff.leave.LeaveCalendar;
import com.ndai.staff.org.OrgRepositories.DepartmentRepository;
import com.ndai.staff.org.Organization;
import com.ndai.staff.org.OrganizationRepository;
import com.ndai.staff.policy.PolicyService;
import com.ndai.staff.security.CurrentUser;
import com.ndai.staff.security.Role;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** Reports, the dashboard and analytics (spec section 16). One query path per figure, so pages agree (RP-11). */
@Service
class ReportService {

    record Table(String id, List<String> columns, List<List<Object>> rows) {
    }

    /** RP-01: each panel is { data } or { error }, so one failure doesn't blank the page. */
    record Panel(Object data, String error) {
    }

    static final Set<String> REPORTS = Set.of("headcount", "leave-liability", "leave-taken", "attendance", "probation",
            "contracts-expiring", "review-completion", "policy-acks");
    /** RP-08: what Finance may run (no scores). */
    static final Set<String> FINANCE_REPORTS = Set.of("leave-liability", "leave-taken", "attendance", "contracts-expiring", "review-completion");

    private final EmployeeRepository employees;
    private final EmployeeService employeeService;
    private final ContractRepository contracts;
    private final DepartmentRepository departments;
    private final LeaveBalances leave;
    private final LeaveCalendar leaveCalendar;
    private final AttendanceTotals attendance;
    private final PolicyService policies;
    private final OrganizationRepository orgs;
    private final AuditService audit;
    private final JdbcTemplate jdbc;

    ReportService(EmployeeRepository employees, EmployeeService employeeService, ContractRepository contracts,
                  DepartmentRepository departments, LeaveBalances leave, LeaveCalendar leaveCalendar, AttendanceTotals attendance,
                  PolicyService policies, OrganizationRepository orgs, AuditService audit, JdbcTemplate jdbc) {
        this.employees = employees;
        this.employeeService = employeeService;
        this.contracts = contracts;
        this.departments = departments;
        this.leave = leave;
        this.leaveCalendar = leaveCalendar;
        this.attendance = attendance;
        this.policies = policies;
        this.orgs = orgs;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    // ---------- Reports ----------

    @Transactional(readOnly = true)
    Table report(String id, String period, Integer days, UUID cycleId) {
        CurrentUser u = CurrentUser.get();
        if (!REPORTS.contains(id)) throw ApiException.notFound("Report " + id);
        boolean finance = u.has(Role.FINANCE) && !u.isHr();
        if (finance && !FINANCE_REPORTS.contains(id)) throw ApiException.forbidden();
        if (!u.isHr() && !finance && !u.has(Role.MANAGER)) throw ApiException.forbidden();
        Organization org = orgs.require(u.orgId());
        List<Employee> people = people(u);
        Map<UUID, String> deptNames = departments.findAll().stream().collect(Collectors.toMap(d -> d.getId(), d -> d.getName()));
        YearMonth month = period == null ? YearMonth.from(org.today()).minusMonths(1) : Periods.parse(period);
        Table t = switch (id) {
            case "headcount" -> {
                Map<String, Long> counts = new TreeMap<>(people.stream().collect(Collectors.groupingBy(
                        e -> deptNames.getOrDefault(e.getDepartmentId(), "No department") + "|" + e.getStatus(), Collectors.counting())));
                yield new Table(id, List.of("Department", "Status", "People"), counts.entrySet().stream()
                        .map(en -> List.<Object>of(en.getKey().split("\\|")[0], en.getKey().split("\\|")[1], en.getValue())).toList());
            }
            case "leave-liability" -> {
                Map<UUID, Contract> current = currentContracts();
                List<List<Object>> rows = new ArrayList<>();
                for (Employee e : people) {
                    BigDecimal balance = leave.annualBalance(e.getId());
                    Contract c = current.get(e.getId());
                    BigDecimal pay = c == null ? null : c.getBasicPay();
                    BigDecimal value = pay == null ? null : balance.max(BigDecimal.ZERO).multiply(pay)
                            .divide(BigDecimal.valueOf(org.getPayoutDivisor()), 2, RoundingMode.HALF_UP);
                    rows.add(List.of(e.getEmployeeNumber(), e.displayName(), deptNames.getOrDefault(e.getDepartmentId(), ""),
                            balance, pay == null ? "" : pay, value == null ? "" : value));
                }
                yield new Table(id, List.of("Number", "Name", "Department", "Annual days", "Basic pay", "Liability (" + org.getCurrency() + ")"), rows);
            }
            case "leave-taken" -> new Table(id, List.of("Number", "Name", "Department", "Days taken (" + month + ")"), people.stream()
                    .map(e -> List.<Object>of(e.getEmployeeNumber(), e.displayName(), deptNames.getOrDefault(e.getDepartmentId(), ""),
                            leave.takenBetween(e.getId(), month.toString(), month.toString(), null))).toList());
            case "attendance" -> {
                Map<UUID, AttendanceTotals.Totals> totals = attendance.forRange(people, month.atDay(1), month.atEndOfMonth());
                yield new Table(id, List.of("Number", "Name", "Department", "Expected", "Present", "With notice", "Without notice", "Late", "%", "Closed"),
                        people.stream().map(e -> {
                            AttendanceTotals.Totals x = totals.get(e.getId());
                            BigDecimal pct = x.expectedDays().signum() == 0 ? null
                                    : x.presentDays().multiply(BigDecimal.valueOf(100)).divide(x.expectedDays(), 1, RoundingMode.HALF_UP);
                            return List.<Object>of(e.getEmployeeNumber(), e.displayName(), deptNames.getOrDefault(e.getDepartmentId(), ""),
                                    x.expectedDays(), x.presentDays(), x.absentWithNotice(), x.absentNoNotice(), x.lateDays(),
                                    pct == null ? "" : pct, x.closed());
                        }).toList());
            }
            case "probation" -> {
                Map<UUID, Contract> current = currentContracts();
                yield new Table(id, List.of("Number", "Name", "Department", "Probation ends", "Days left"), people.stream()
                        .filter(e -> e.getStatus() == EmployeeStatus.PROBATION && current.containsKey(e.getId())
                                && current.get(e.getId()).probationEnds() != null)
                        .sorted(Comparator.comparing(e -> current.get(e.getId()).probationEnds()))
                        .map(e -> {
                            LocalDate end = current.get(e.getId()).probationEnds();
                            return List.<Object>of(e.getEmployeeNumber(), e.displayName(), deptNames.getOrDefault(e.getDepartmentId(), ""),
                                    end, ChronoUnit.DAYS.between(org.today(), end));
                        }).toList());
            }
            case "contracts-expiring" -> {
                int window = days == null ? 60 : days;
                Map<UUID, Employee> byId = people.stream().collect(Collectors.toMap(Employee::getId, Function.identity()));
                yield new Table(id, List.of("Number", "Name", "Contract", "Ends", "Days left"),
                        contracts.findEndingBetween(org.today().minusDays(1), org.today().plusDays(window)).stream()
                                .filter(c -> byId.containsKey(c.getEmployeeId()))
                                .map(c -> List.<Object>of(byId.get(c.getEmployeeId()).getEmployeeNumber(), byId.get(c.getEmployeeId()).displayName(),
                                        c.getType().name(), c.getEndDate(), ChronoUnit.DAYS.between(org.today(), c.getEndDate()))).toList());
            }
            case "review-completion" -> {
                UUID cycle = cycleId != null ? cycleId : jdbc.query(
                        "select id from review_cycles where organization_id = ? and status <> 'DRAFT' order by period_start desc limit 1",
                        (rs, i) -> (UUID) rs.getObject(1), u.orgId()).stream().findFirst().orElse(null);
                if (cycle == null) yield new Table(id, List.of("Number", "Name", "Status"), List.of());
                Set<UUID> visible = people.stream().map(Employee::getId).collect(Collectors.toSet());
                Map<UUID, Employee> byId = people.stream().collect(Collectors.toMap(Employee::getId, Function.identity()));
                boolean scores = u.isHr(); // D-14: Finance gets completion only
                List<List<Object>> rows = jdbc.query("select employee_id, status, final_score, rating from reviews where organization_id = ? and cycle_id = ?",
                                (rs, i) -> new Object[]{rs.getObject(1), rs.getString(2), rs.getObject(3), rs.getString(4)}, u.orgId(), cycle).stream()
                        .filter(r -> visible.contains((UUID) r[0]))
                        .map(r -> {
                            Employee e = byId.get((UUID) r[0]);
                            List<Object> row = new ArrayList<>(List.of(e.getEmployeeNumber(), e.displayName(), r[1]));
                            if (scores) {
                                row.add(r[2] == null ? "" : r[2]);
                                row.add(r[3] == null ? "" : r[3]);
                            }
                            return row;
                        }).toList();
                yield new Table(id, scores ? List.of("Number", "Name", "Status", "Final score", "Rating") : List.of("Number", "Name", "Status"), rows);
            }
            default -> { // policy-acks
                if (!u.isHr()) throw ApiException.forbidden();
                Map<UUID, Integer> pct = policies.completion();
                Map<UUID, String> titles = new LinkedHashMap<>();
                jdbc.query("select id, title from policies where organization_id = ? and deleted_at is null order by title",
                        rs -> {
                            titles.put((UUID) rs.getObject(1), rs.getString(2));
                        }, u.orgId());
                yield new Table(id, List.of("Policy", "Acknowledged %"), pct.entrySet().stream()
                        .map(en -> List.<Object>of(titles.getOrDefault(en.getKey(), ""), en.getValue())).toList());
            }
        };
        return t;
    }

    /** RP-09: CSV with a BOM, quoted, formula-safe; every export audited with its row count and filters. */
    byte[] csv(Table t, String filters) {
        audit.record("report.export", "report", null, t.id() + " " + t.rows().size() + " rows " + filters);
        return Csv.write(t.columns(), t.rows());
    }

    // ---------- Dashboard ----------

    @Transactional(readOnly = true)
    Map<String, Panel> dashboard() {
        CurrentUser u = CurrentUser.get();
        Organization org = orgs.require(u.orgId());
        LocalDate today = org.today();
        Map<String, Panel> panels = new LinkedHashMap<>();
        if (u.employeeId() != null) {
            panel(panels, "myBalances", () -> Map.of("annualAvailable", leave.annualAvailable(u.employeeId())));
            panel(panels, "tasks", () -> jdbc.queryForObject("""
                    select count(*) from tasks where organization_id = ? and done_at is null
                      and (assignee_id = ? or assignee_role = any(?)) and (subject_id is null or subject_id <> ?)""",
                    Long.class, u.orgId(), u.employeeId(), roles(u), u.employeeId()));
            panel(panels, "awayToday", () -> leaveCalendar.entries(today, today, null));
        }
        panel(panels, "celebrations", () -> jdbc.queryForList("""
                select id, first_name, last_name, to_char(date_of_birth, 'MM-DD') as birthday
                from employees where organization_id = ? and deleted_at is null and status <> 'EXITED' and show_birthday
                  and date_of_birth is not null and to_char(date_of_birth, 'MM-DD') between to_char(?::date, 'MM-DD') and to_char(?::date, 'MM-DD')""",
                u.orgId(), today, today.plusDays(14)));
        boolean staffView = u.isHr() || u.has(Role.MANAGER);
        if (staffView) {
            List<Employee> people = people(u);
            panel(panels, "headcountByStatus", () -> people.stream().collect(Collectors.groupingBy(e -> e.getStatus().name(), TreeMap::new, Collectors.counting())));
            panel(panels, "headcountByDepartment", () -> {
                Map<UUID, String> names = departments.findAll().stream().collect(Collectors.toMap(d -> d.getId(), d -> d.getName()));
                return people.stream().collect(Collectors.groupingBy(e -> names.getOrDefault(e.getDepartmentId(), "No department"), TreeMap::new, Collectors.counting()));
            });
            panel(panels, "attendanceThisMonth", () -> totals(people, YearMonth.from(today), today));
            panel(panels, "attendanceLastMonth", () -> totals(people, YearMonth.from(today).minusMonths(1), null));
            panel(panels, "pendingDecisions", () -> jdbc.queryForObject("""
                    select count(*) from tasks where organization_id = ? and done_at is null and type = 'APPROVAL'
                      and (assignee_id = ? or assignee_role = any(?)) and (subject_id is null or subject_id <> ?)""",
                    Long.class, u.orgId(), u.employeeId(), roles(u), u.employeeId()));
            panel(panels, "reviewStages", () -> jdbc.queryForList("""
                    select c.name as cycle, r.status, count(*) as reviews from reviews r join review_cycles c on c.id = r.cycle_id
                    where r.organization_id = ? and c.status = 'OPEN' group by c.name, r.status order by c.name, r.status""", u.orgId()));
            panel(panels, "teamLeaveFiveWeeks", () -> leaveCalendar.entries(today, today.plusWeeks(5), null));
        }
        if (u.isHr()) {
            panel(panels, "policyCompletion", policies::completion);
            panel(panels, "documentsExpiring30Days", () -> jdbc.queryForObject("""
                    select count(*) from employee_documents where organization_id = ? and deleted_at is null and expiry_date between ? and ?""",
                    Long.class, u.orgId(), today, today.plusDays(30)));
            panel(panels, "probationEnding30Days", () -> report("probation", null, null, null).rows().stream()
                    .filter(r -> ((Number) r.get(4)).longValue() <= 30).count());
        }
        if (u.has(Role.FINANCE) || u.isHr()) {
            panel(panels, "basicPayTotal", () -> currentContracts().values().stream().map(Contract::getBasicPay)
                    .filter(p -> p != null).reduce(BigDecimal.ZERO, BigDecimal::add));
            panel(panels, "leaveLiability", () -> report("leave-liability", null, null, null).rows().stream()
                    .map(r -> r.get(5)).filter(v -> v instanceof BigDecimal).map(v -> (BigDecimal) v).reduce(BigDecimal.ZERO, BigDecimal::add));
            panel(panels, "unpaidDaysLastMonth", () -> {
                YearMonth m = YearMonth.from(today).minusMonths(1);
                return people(u).stream().map(e -> leave.unpaidDays(e.getId(), m.atDay(1), m.atEndOfMonth())).reduce(BigDecimal.ZERO, BigDecimal::add);
            });
        }
        return panels;
    }

    // ---------- Analytics ----------

    /** RP-05/RP-06/RP-07: Finance gets no score figures; averages over fewer than 3 people are withheld except for HR. */
    @Transactional(readOnly = true)
    Map<String, Object> analytics(int months, UUID departmentId) {
        CurrentUser u = CurrentUser.get();
        if (!u.isHr() && !u.has(Role.MANAGER) && !u.has(Role.FINANCE)) throw ApiException.forbidden();
        Organization org = orgs.require(u.orgId());
        List<Employee> people = people(u).stream().filter(e -> departmentId == null || departmentId.equals(e.getDepartmentId())).toList();
        Map<UUID, String> names = departments.findAll().stream().collect(Collectors.toMap(d -> d.getId(), d -> d.getName()));
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> attendanceByMonth = new ArrayList<>();
        YearMonth last = YearMonth.from(org.today()).minusMonths(1);
        for (int i = months - 1; i >= 0; i--) {
            YearMonth m = last.minusMonths(i);
            Map<UUID, AttendanceTotals.Totals> t = attendance.forRange(people, m.atDay(1), m.atEndOfMonth());
            Map<String, List<Employee>> byDept = people.stream().collect(Collectors.groupingBy(e -> names.getOrDefault(e.getDepartmentId(), "No department")));
            for (var d : byDept.entrySet()) {
                BigDecimal exp = d.getValue().stream().map(e -> t.get(e.getId()).expectedDays()).reduce(BigDecimal.ZERO, BigDecimal::add);
                BigDecimal pres = d.getValue().stream().map(e -> t.get(e.getId()).presentDays()).reduce(BigDecimal.ZERO, BigDecimal::add);
                int late = d.getValue().stream().mapToInt(e -> t.get(e.getId()).lateDays()).sum();
                int noNotice = d.getValue().stream().mapToInt(e -> t.get(e.getId()).absentNoNotice()).sum();
                int withNotice = d.getValue().stream().mapToInt(e -> t.get(e.getId()).absentWithNotice()).sum();
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("month", m.toString());
                row.put("department", d.getKey());
                row.put("people", d.getValue().size());
                boolean show = u.isHr() || d.getValue().size() >= 3;
                row.put("attendancePct", !show || exp.signum() == 0 ? null : pres.multiply(BigDecimal.valueOf(100)).divide(exp, 1, RoundingMode.HALF_UP));
                row.put("lateDays", show ? late : null);
                row.put("absentWithNotice", show ? withNotice : null);
                row.put("absentNoNotice", show ? noNotice : null);
                attendanceByMonth.add(row);
            }
        }
        out.put("attendanceByDepartmentAndMonth", attendanceByMonth);
        if (!(u.has(Role.FINANCE) && !u.isHr())) {
            List<UUID> ids = people.stream().map(Employee::getId).toList();
            List<Map<String, Object>> scores = ids.isEmpty() ? List.of() : jdbc.queryForList("""
                    select to_char(c.period_start, 'YYYY-MM') as period, count(r.final_score) as people, round(avg(r.final_score), 1) as average
                    from reviews r join review_cycles c on c.id = r.cycle_id
                    where r.organization_id = ? and r.final_score is not null and r.status in ('SHARED','ACKNOWLEDGED','DISPUTED','SIGNED','CLOSED')
                      and r.employee_id = any(?) group by 1 order by 1""", u.orgId(), ids.toArray(new UUID[0]));
            scores.forEach(row -> {
                if (!u.isHr() && ((Number) row.get("people")).intValue() < 3) row.put("average", null);
            });
            out.put("averageScoreByPeriod", scores);
            out.put("ratings", ids.isEmpty() ? List.of() : jdbc.queryForList("""
                    select rating, count(*) as reviews from reviews where organization_id = ? and rating is not null
                      and status in ('SHARED','ACKNOWLEDGED','DISPUTED','SIGNED','CLOSED') and employee_id = any(?) group by rating order by rating""",
                    u.orgId(), ids.toArray(new UUID[0])));
        }
        List<UUID> ids = people.stream().map(Employee::getId).toList();
        out.put("leaveTakenByType", ids.isEmpty() ? List.of() : jdbc.queryForList("""
                select t.code, t.name, -sum(l.days) as days from leave_ledger l join leave_types t on t.id = l.leave_type_id
                where l.organization_id = ? and l.entry_type in ('TAKEN','REFUND') and l.period >= ? and l.employee_id = any(?)
                group by t.code, t.name order by days desc""", u.orgId(), last.minusMonths(months - 1).toString(), ids.toArray(new UUID[0])));
        if (u.isHr()) out.put("policyReading", policies.completion());
        return out;
    }

    // ---------- Internals ----------

    /** HR and Finance: everyone; managers: themselves and their reports (RP: "D"). */
    private List<Employee> people(CurrentUser u) {
        return employeeService.visibleEmployees(true);
    }

    private Map<UUID, Contract> currentContracts() {
        return contracts.findByCurrentTrue().stream().collect(Collectors.toMap(Contract::getEmployeeId, c -> c, (a, b) -> a));
    }

    private Map<String, Object> totals(List<Employee> people, YearMonth m, LocalDate upTo) {
        Map<UUID, AttendanceTotals.Totals> t = attendance.forRange(people, m.atDay(1), upTo != null ? upTo : m.atEndOfMonth());
        BigDecimal exp = t.values().stream().map(AttendanceTotals.Totals::expectedDays).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal pres = t.values().stream().map(AttendanceTotals.Totals::presentDays).reduce(BigDecimal.ZERO, BigDecimal::add);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("period", m.toString());
        out.put("expectedDays", exp);
        out.put("presentDays", pres);
        out.put("attendancePct", exp.signum() == 0 ? null : pres.multiply(BigDecimal.valueOf(100)).divide(exp, 1, RoundingMode.HALF_UP));
        out.put("lateDays", t.values().stream().mapToInt(AttendanceTotals.Totals::lateDays).sum());
        return out;
    }

    private static String[] roles(CurrentUser u) {
        List<String> r = new ArrayList<>(u.roles().stream().map(Enum::name).toList());
        if (u.isAdmin()) r.add("HR");
        return r.toArray(new String[0]);
    }

    private static void panel(Map<String, Panel> panels, String name, Supplier<Object> data) {
        try {
            panels.put(name, new Panel(data.get(), null));
        } catch (RuntimeException e) {
            panels.put(name, new Panel(null, "Couldn't load this panel"));
        }
    }
}
