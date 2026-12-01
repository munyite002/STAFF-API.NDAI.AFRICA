package com.ndai.staff.leave;

import com.ndai.staff.audit.AuditService;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.TenantEntity;
import com.ndai.staff.attendance.AttendanceTotals;
import com.ndai.staff.inbox.Event;
import com.ndai.staff.inbox.InboxService;
import com.ndai.staff.inbox.InboxService.NewTask;
import com.ndai.staff.inbox.TaskType;
import com.ndai.staff.employee.Employee;
import com.ndai.staff.employee.EmployeeRepository;
import com.ndai.staff.employee.EmployeeService;
import com.ndai.staff.employee.EmployeeStatus;
import com.ndai.staff.leave.LeaveDtos.AccrualResult;
import com.ndai.staff.leave.LeaveDtos.AdjustmentRequest;
import com.ndai.staff.leave.LeaveDtos.ApprovalResponse;
import com.ndai.staff.leave.LeaveDtos.BalanceResponse;
import com.ndai.staff.leave.LeaveDtos.CalendarEntry;
import com.ndai.staff.leave.LeaveDtos.Issue;
import com.ndai.staff.leave.LeaveDtos.LeaveRequestInput;
import com.ndai.staff.leave.LeaveDtos.LeaveRequestResponse;
import com.ndai.staff.leave.LeaveDtos.LeaveTypeRequest;
import com.ndai.staff.leave.LeaveDtos.LeaveTypeResponse;
import com.ndai.staff.leave.LeaveDtos.LedgerResponse;
import com.ndai.staff.leave.LeaveDtos.Permissions;
import com.ndai.staff.leave.LeaveDtos.PreviewResponse;
import com.ndai.staff.leave.LeaveRecords.Approval;
import com.ndai.staff.leave.LeaveRecords.EntryType;
import com.ndai.staff.leave.LeaveRecords.LedgerEntry;
import com.ndai.staff.leave.LeaveRepositories.ApprovalRepository;
import com.ndai.staff.leave.LeaveRepositories.LeaveRequestRepository;
import com.ndai.staff.leave.LeaveRepositories.LeaveTypeRepository;
import com.ndai.staff.leave.LeaveRepositories.LedgerRepository;
import com.ndai.staff.leave.LeaveRequest.Status;
import com.ndai.staff.leave.LeaveRequest.Step;
import com.ndai.staff.org.Holiday;
import com.ndai.staff.org.OrgRepositories.HolidayRepository;
import com.ndai.staff.org.Organization;
import com.ndai.staff.org.OrganizationRepository;
import com.ndai.staff.security.CurrentUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
class LeaveService {

    private static final UUID NONE = new UUID(0, 0);
    private static final BigDecimal MAX_ADJUSTMENT = BigDecimal.valueOf(60);

    private final LeaveTypeRepository types;
    private final LeaveRequestRepository requests;
    private final LedgerRepository ledger;
    private final ApprovalRepository approvals;
    private final EmployeeService employeeService;
    private final EmployeeRepository employees;
    private final OrganizationRepository orgs;
    private final HolidayRepository holidays;
    private final AuditService audit;
    private final InboxService inbox;
    private final AttendanceTotals attendance;
    private final LeaveExtras.DelegationRepo delegations;
    private final com.ndai.staff.org.ScheduleService schedules;

    LeaveService(LeaveTypeRepository types, LeaveRequestRepository requests, LedgerRepository ledger,
                 ApprovalRepository approvals, EmployeeService employeeService, EmployeeRepository employees,
                 OrganizationRepository orgs, HolidayRepository holidays, AuditService audit, InboxService inbox,
                 @org.springframework.context.annotation.Lazy AttendanceTotals attendance, LeaveExtras.DelegationRepo delegations,
                 com.ndai.staff.org.ScheduleService schedules) {
        this.schedules = schedules;
        this.inbox = inbox;
        this.attendance = attendance;
        this.delegations = delegations;
        this.types = types;
        this.requests = requests;
        this.ledger = ledger;
        this.approvals = approvals;
        this.employeeService = employeeService;
        this.employees = employees;
        this.orgs = orgs;
        this.holidays = holidays;
        this.audit = audit;
    }

    // ---------- Types ----------

    @Transactional(readOnly = true)
    List<LeaveTypeResponse> listTypes() {
        return types.findAllByOrderByName().stream().map(LeaveTypeResponse::of).toList();
    }

    @Transactional
    LeaveTypeResponse saveType(UUID id, LeaveTypeRequest r) {
        LeaveType t = id == null ? new LeaveType() : type(id);
        if (r.monthlyAccrual() != null && r.yearlyGrant() != null) {
            throw ApiException.badRequest("A leave type accrues monthly or is granted yearly, not both");
        }
        t.name = r.name().trim();
        t.code = r.code();
        t.color = r.color();
        t.paidPct = r.paidPct();
        t.monthlyAccrual = r.monthlyAccrual();
        t.yearlyGrant = r.yearlyGrant();
        t.unlimited = r.unlimited();
        t.countsWeekends = r.countsWeekends();
        t.countsHolidays = r.countsHolidays();
        t.allowNegative = r.allowNegative();
        t.maxNegative = r.maxNegative() == null ? BigDecimal.ZERO : r.maxNegative();
        t.allowDuringProbation = r.allowDuringProbation();
        t.minNoticeDays = r.minNoticeDays();
        t.approvalChain = r.approvalChain();
        t.active = r.active();
        types.saveAndFlush(t);
        audit.record(id == null ? "leave_type.create" : "leave_type.update", "leave_type", t.getId(), t.code);
        return LeaveTypeResponse.of(t);
    }

    // ---------- Balances and ledger ----------

    @Transactional(readOnly = true)
    List<BalanceResponse> balances(UUID employeeId) {
        Employee e = employeeService.requireInScope(employeeId, true);
        Organization org = org();
        List<LedgerEntry> entries = ledger.findByEmployeeIdOrderByCreatedAt(e.getId());
        List<LeaveRequest> pending = requests.findByEmployeeIdAndStatus(e.getId(), Status.PENDING);
        return types.findByActiveTrueOrderByName().stream()
                .map(t -> balance(t, entries, pending, org.today().getYear())).toList();
    }

    @Transactional(readOnly = true)
    List<LedgerResponse> ledger(UUID employeeId, UUID leaveTypeId) {
        employeeService.requireInScope(employeeId, true);
        List<LedgerEntry> rows = leaveTypeId == null ? ledger.findByEmployeeIdOrderByCreatedAt(employeeId)
                : ledger.findByEmployeeIdAndLeaveTypeIdOrderByCreatedAt(employeeId, leaveTypeId);
        return rows.stream().map(LedgerResponse::of).toList();
    }

    /** Yearly-grant types only count this year's rows: grants don't carry over. */
    private static BalanceResponse balance(LeaveType t, List<LedgerEntry> entries, Collection<LeaveRequest> pending, int year) {
        String yearPrefix = String.valueOf(year);
        List<LedgerEntry> ofType = entries.stream().filter(l -> l.leaveTypeId.equals(t.getId())).toList();
        BigDecimal total = ofType.stream().filter(l -> t.yearlyGrant == null || l.period.startsWith(yearPrefix))
                .map(l -> l.days).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal pend = pending.stream().filter(r -> r.leaveTypeId.equals(t.getId()))
                .map(r -> r.days).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal taken = ofType.stream()
                .filter(l -> (l.entryType == EntryType.TAKEN || l.entryType == EntryType.REFUND) && l.period.startsWith(yearPrefix))
                .map(l -> l.days).reduce(BigDecimal.ZERO, BigDecimal::add).negate();
        return t.unlimited
                ? new BalanceResponse(t.getId(), t.code, t.name, t.color, true, null, pend, null, taken)
                : new BalanceResponse(t.getId(), t.code, t.name, t.color, false, total, pend, total.subtract(pend), taken);
    }

    @Transactional
    LedgerResponse adjust(AdjustmentRequest r) {
        CurrentUser u = CurrentUser.get();
        if (u.isSelf(r.employeeId())) throw ApiException.selfAction(); // LV-22
        Employee e = employeeService.require(r.employeeId());
        LeaveType t = type(r.leaveTypeId());
        EntryType entryType = r.entryType() == null ? EntryType.ADJUSTMENT : r.entryType();
        if (entryType != EntryType.ADJUSTMENT && entryType != EntryType.OPENING_BALANCE) {
            throw ApiException.badRequest("entryType must be ADJUSTMENT or OPENING_BALANCE");
        }
        if (r.days().signum() == 0 || !LeaveRules.isHalfStep(r.days()) || r.days().abs().compareTo(MAX_ADJUSTMENT) > 0) {
            throw ApiException.badRequest("days must be a non-zero step of 0.5 between -60 and 60");
        }
        String period = YearMonth.from(org().today()).toString();
        LedgerEntry row = ledger.save(new LedgerEntry(e.getId(), t.getId(), entryType, r.days(), period, null,
                r.reason().trim(), u.userId()));
        audit.record("leave.adjust", "employee", e.getId(), t.code + " " + r.days() + ": " + r.reason().trim());
        return LedgerResponse.of(row);
    }

    // ---------- Requests ----------

    private record Evaluation(BigDecimal days, BigDecimal available, List<Issue> errors, List<Issue> warnings,
                              List<Step> chain) {
    }

    @Transactional(readOnly = true)
    PreviewResponse preview(LeaveRequestInput in) {
        Employee e = employeeService.require(CurrentUser.get().requireEmployeeId());
        LeaveType t = type(in.leaveTypeId());
        Evaluation ev = evaluate(e, t, in, NONE, org());
        BigDecimal after = ev.available() == null ? null : ev.available().subtract(ev.days());
        return new PreviewResponse(ev.days(), ev.available(), after, ev.errors(), ev.warnings(), ev.chain());
    }

    @Transactional
    LeaveRequestResponse submit(LeaveRequestInput in) {
        return create(in, false);
    }

    /** asDraft keeps it a draft: saved with its warnings and errors, submitted later. */
    @Transactional
    LeaveRequestResponse create(LeaveRequestInput in, boolean asDraft) {
        CurrentUser u = CurrentUser.get();
        // LV-13: lock the employee row so two parallel requests can't overdraw the balance.
        Employee e = employees.findLocked(u.requireEmployeeId()).orElseThrow(() -> ApiException.notFound("Employee"));
        LeaveType t = type(in.leaveTypeId());
        if (in.relieverId() != null) {
            if (in.relieverId().equals(e.getId())) throw ApiException.badRequest("You can't be your own reliever");
            employeeService.require(in.relieverId());
        }
        Evaluation ev = evaluate(e, t, in, NONE, org());
        if (in.endDate().isBefore(in.startDate())) throw ApiException.badRequest("The end date is before the start date");
        if (!asDraft && !ev.errors().isEmpty()) {
            Issue first = ev.errors().getFirst();
            throw ApiException.unprocessable(first.code(), first.message());
        }
        LeaveRequest r = new LeaveRequest();
        r.status = asDraft ? Status.DRAFT : Status.PENDING;
        r.employeeId = e.getId();
        r.leaveTypeId = t.getId();
        r.startDate = in.startDate();
        r.endDate = in.endDate();
        r.startHalf = in.startHalf();
        r.endHalf = in.endHalf();
        r.days = ev.days();
        r.reason = in.reason();
        r.relieverId = in.relieverId();
        r.handover = in.handover();
        r.chain = ev.chain().stream().map(Step::name).collect(Collectors.joining(","));
        r.currentStep = asDraft ? null : ev.chain().getFirst();
        requests.save(r);
        if (!asDraft) route(r, e);
        audit.record(asDraft ? "leave.draft" : "leave.submit", "leave_request", r.getId(), t.code + " " + r.days);
        return toResponses(List.of(r), true).getFirst();
    }

    /** HR records leave on someone's behalf as approved (absence notice converted). Same checks, same ledger. */
    @Transactional
    UUID recordApproved(UUID employeeId, UUID leaveTypeId, LocalDate start, LocalDate end, String reason) {
        CurrentUser u = CurrentUser.get();
        if (u.isSelf(employeeId)) throw ApiException.selfAction();
        Employee e = employees.findLocked(employeeId).orElseThrow(() -> ApiException.notFound("Employee"));
        LeaveType t = type(leaveTypeId);
        LeaveRequestInput in = new LeaveRequestInput(t.getId(), start, end, false, false, reason, null, null);
        Evaluation ev = evaluate(e, t, in, NONE, org());
        if (!ev.errors().isEmpty()) throw ApiException.unprocessable(ev.errors().getFirst().code(), ev.errors().getFirst().message());
        LeaveRequest r = new LeaveRequest();
        r.employeeId = e.getId();
        r.leaveTypeId = t.getId();
        r.startDate = start;
        r.endDate = end;
        r.days = ev.days();
        r.reason = reason;
        r.chain = "HR";
        r.currentStep = Step.HR;
        requests.save(r);
        Approval a = new Approval();
        a.requestId = r.getId();
        a.step = Step.HR;
        a.approverId = u.requireEmployeeId();
        a.decision = "APPROVED";
        a.comment = "Recorded by HR";
        approvals.save(a);
        finalApprove(r, u);
        inbox.notify(e.getId(), Event.LEAVE_DECIDED, "HR recorded leave for you from " + start, null, "/leave/requests/" + r.getId());
        audit.record("leave.recorded", "leave_request", r.getId(), t.code + " " + r.days);
        return r.getId();
    }

    /** Replace a draft's details. */
    @Transactional
    LeaveRequestResponse updateDraft(UUID id, LeaveRequestInput in) {
        CurrentUser u = CurrentUser.get();
        LeaveRequest r = request(id);
        if (!u.isSelf(r.employeeId)) throw ApiException.notFound("Leave request");
        if (r.status != Status.DRAFT) throw ApiException.conflict("INVALID_TRANSITION", "Only a draft can be edited");
        if (in.endDate().isBefore(in.startDate())) throw ApiException.badRequest("The end date is before the start date");
        Employee e = employeeService.require(r.employeeId);
        LeaveType t = type(r.leaveTypeId);
        Evaluation ev = evaluate(e, t, in, r.getId(), org());
        r.startDate = in.startDate();
        r.endDate = in.endDate();
        r.startHalf = in.startHalf();
        r.endHalf = in.endHalf();
        r.days = ev.days();
        r.reason = in.reason();
        r.relieverId = in.relieverId();
        r.handover = in.handover();
        return toResponses(List.of(r), true).getFirst();
    }

    /** A draft becomes a request: every check runs again under the lock (LV-13). */
    @Transactional
    LeaveRequestResponse submitDraft(UUID id) {
        CurrentUser u = CurrentUser.get();
        LeaveRequest r = request(id);
        if (!u.isSelf(r.employeeId)) throw ApiException.notFound("Leave request");
        if (r.status != Status.DRAFT) throw ApiException.conflict("INVALID_TRANSITION", "Only a draft can be submitted");
        Employee e = employees.findLocked(r.employeeId).orElseThrow();
        LeaveType t = type(r.leaveTypeId);
        Evaluation ev = evaluate(e, t, new LeaveRequestInput(t.getId(), r.startDate, r.endDate, r.startHalf, r.endHalf, null, null, null), r.getId(), org());
        if (!ev.errors().isEmpty()) throw ApiException.unprocessable(ev.errors().getFirst().code(), ev.errors().getFirst().message());
        r.days = ev.days();
        r.chain = ev.chain().stream().map(Step::name).collect(Collectors.joining(","));
        r.currentStep = ev.chain().getFirst();
        r.status = Status.PENDING;
        route(r, e);
        audit.record("leave.submit", "leave_request", r.getId(), t.code + " " + r.days);
        return toResponses(List.of(r), true).getFirst();
    }

    /** LV-21: during the leave, the manager or HR calls the person back; unused days are refunded, the original end kept. */
    @Transactional
    LeaveRequestResponse recall(UUID id, LocalDate returnDate) {
        CurrentUser u = CurrentUser.get();
        LeaveRequest r = request(id);
        Employee e = employeeService.require(r.employeeId);
        if (u.isSelf(e.getId())) throw ApiException.selfAction();
        if (!u.isHr() && !EmployeeService.isDirectReport(e, u) && !u.isSelf(approverFor(e))) throw ApiException.forbidden();
        LocalDate today = org().today();
        if (r.status != Status.APPROVED || today.isBefore(r.startDate) || today.isAfter(r.endDate)) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only leave that is under way can be recalled");
        }
        if (!returnDate.isAfter(r.startDate) || returnDate.isAfter(r.endDate)) {
            throw ApiException.badRequest("The return date must be after the first day and no later than the last");
        }
        LeaveType t = type(r.leaveTypeId);
        Set<LocalDate> hol = holidays.findByDateBetweenOrderByDate(r.startDate, r.endDate).stream().map(Holiday::getDate).collect(Collectors.toSet());
        LocalDate newEnd = returnDate.minusDays(1);
        BigDecimal kept = LeaveRules.countDays(r.startDate, newEnd, r.startHalf, false, org().workDaySet(), hol, t.countsWeekends, t.countsHolidays);
        BigDecimal refund = r.days.subtract(kept);
        if (refund.signum() > 0) {
            ledger.save(new LedgerEntry(r.employeeId, r.leaveTypeId, EntryType.REFUND, refund, YearMonth.from(r.startDate).toString(),
                    r.getId(), "Recalled from leave", u.userId()));
        }
        r.originalEnd = r.endDate;
        r.endDate = newEnd;
        r.endHalf = false;
        r.days = kept;
        r.recalledAt = Instant.now();
        inbox.notify(r.employeeId, Event.LEAVE_DECIDED, "You have been recalled from leave from " + returnDate, null, "/leave/requests/" + r.getId());
        audit.record("leave.recall", "leave_request", r.getId(), "return " + returnDate + ", refund " + refund);
        return toResponses(List.of(r), true).getFirst();
    }

    /** Task and notification for whoever decides the current step (LV-15). */
    private void route(LeaveRequest r, Employee e) {
        inbox.completeTasks("leave_request", r.getId());
        String title = "Leave request from " + e.displayName() + " (" + r.days.stripTrailingZeros().toPlainString() + " days)";
        if (r.currentStep == Step.MANAGER) {
            UUID approver = approverFor(e);
            if (approver != null) {
                inbox.task(NewTask.forPerson(approver, TaskType.APPROVAL, title, "/leave/requests/" + r.getId(), "leave_request", r.getId(), e.getId()).due(r.startDate));
                inbox.notify(approver, Event.LEAVE_SUBMITTED, title, null, "/leave/requests/" + r.getId());
                return;
            }
        }
        inbox.task(NewTask.forRole("HR", TaskType.APPROVAL, title, "/leave/requests/" + r.getId(), "leave_request", r.getId(), e.getId()).due(r.startDate));
    }

    /**
     * LV-15: an active delegation, else the manager, else (if the manager is on leave today) the manager's manager.
     * Null means HR.
     */
    UUID approverFor(Employee e) {
        UUID manager = e.getManagerId();
        if (manager == null) return null;
        LocalDate today = org().today();
        UUID delegate = delegations.activeDelegate(manager, today);
        if (delegate != null && !delegate.equals(e.getId())) return delegate;
        boolean away = !requests.findInRange(List.of(manager), List.of(Status.APPROVED), today, today).isEmpty();
        if (away) {
            UUID up = employees.findInOrg(manager).map(Employee::getManagerId).orElse(null);
            return up == null || up.equals(e.getId()) ? null : up;
        }
        return manager;
    }

    @Transactional
    LeaveRequestResponse decide(UUID id, boolean approve, String comment) {
        CurrentUser u = CurrentUser.get();
        LeaveRequest r = request(id);
        if (r.status != Status.PENDING) throw ApiException.conflict("ALREADY_DECIDED", "This request has already been decided");
        Employee e = employeeService.require(r.employeeId);
        if (u.isSelf(e.getId())) throw ApiException.selfAction(); // AC-07: nobody decides their own leave
        if (!canDecide(r, e, u)) throw ApiException.forbidden();
        if (!approve && (comment == null || comment.trim().length() < 3)) {
            throw ApiException.badRequest("Give a reason of at least 3 characters when rejecting");
        }

        Approval a = new Approval();
        a.requestId = r.getId();
        a.step = r.currentStep;
        a.approverId = u.requireEmployeeId();
        a.decision = approve ? "APPROVED" : "REJECTED";
        a.comment = comment == null ? null : comment.trim();
        approvals.save(a);

        if (!approve) {
            close(r, Status.REJECTED);
        } else {
            Step next = nextStep(r);
            // LV-15: skip a step whose approver already decided an earlier one (a manager who is also HR).
            if (next == Step.HR && r.currentStep == Step.MANAGER && u.isHr()) next = null;
            if (next != null) {
                r.currentStep = next;
                route(r, e);
            } else {
                finalApprove(r, u);
            }
        }
        if (r.status != Status.PENDING) {
            inbox.completeTasks("leave_request", r.getId());
            inbox.notify(r.employeeId, Event.LEAVE_DECIDED, "Your leave request was " + r.status.name().toLowerCase(), a.comment,
                    "/leave/requests/" + r.getId());
            if (r.status == Status.APPROVED && r.relieverId != null) {
                inbox.notify(r.relieverId, Event.LEAVE_DECIDED, "You are the reliever for " + e.displayName() + " from " + r.startDate,
                        null, "/leave/requests/" + r.getId());
            }
        }
        requests.flush(); // @Version: a parallel decision on the same request fails here with 409
        audit.record(approve ? "leave.approve" : "leave.reject", "leave_request", r.getId(), a.step + " " + a.comment);
        return toResponses(List.of(r), true).getFirst();
    }

    /** LV-18: re-check the balance under the employee lock, then write the taken row. */
    private void finalApprove(LeaveRequest r, CurrentUser u) {
        Employee e = employees.findLocked(r.employeeId).orElseThrow();
        LeaveType t = type(r.leaveTypeId);
        LeaveRequestInput in = new LeaveRequestInput(t.getId(), r.startDate, r.endDate, r.startHalf, r.endHalf, null, null, null);
        Evaluation ev = evaluate(e, t, in, r.getId(), org());
        ev.errors().stream().filter(i -> i.code().equals("LEAVE_INSUFFICIENT_BALANCE")).findFirst().ifPresent(i -> {
            throw ApiException.unprocessable(i.code(), i.message());
        });
        // LV-19: dates in a closed attendance month need an Org Admin.
        for (YearMonth m = YearMonth.from(r.startDate); !m.isAfter(YearMonth.from(r.endDate)); m = m.plusMonths(1)) {
            if (attendance.isClosed(m) && !u.isAdmin()) throw ApiException.conflict("MONTH_CLOSED", m + " is closed for attendance; an Org Admin must approve this");
        }
        ledger.save(new LedgerEntry(r.employeeId, r.leaveTypeId, EntryType.TAKEN, r.days.negate(),
                YearMonth.from(r.startDate).toString(), r.getId(), "Leave taken", u.userId()));
        close(r, Status.APPROVED);
    }

    /** LV-20: pending leave, or approved leave that hasn't started; approved days are refunded in full. */
    @Transactional
    LeaveRequestResponse cancel(UUID id) {
        CurrentUser u = CurrentUser.get();
        LeaveRequest r = request(id);
        if (!u.isSelf(r.employeeId)) throw ApiException.notFound("Leave request");
        LocalDate today = org().today();
        if (r.status == Status.APPROVED && r.startDate.isAfter(today)) {
            ledger.save(new LedgerEntry(r.employeeId, r.leaveTypeId, EntryType.REFUND, r.days,
                    YearMonth.from(r.startDate).toString(), r.getId(), "Cancelled before start", u.userId()));
        } else if (r.status != Status.PENDING && r.status != Status.DRAFT) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only pending leave, or approved leave that hasn't started, can be cancelled");
        }
        close(r, Status.CANCELLED);
        inbox.completeTasks("leave_request", r.getId());
        requests.flush();
        audit.record("leave.cancel", "leave_request", r.getId(), null);
        return toResponses(List.of(r), true).getFirst();
    }

    @Transactional(readOnly = true)
    LeaveRequestResponse get(UUID id) {
        CurrentUser u = CurrentUser.get();
        LeaveRequest r = request(id);
        Employee e = employeeService.require(r.employeeId);
        if (!u.isHr() && !u.isSelf(e.getId()) && !EmployeeService.isDirectReport(e, u)) {
            throw ApiException.notFound("Leave request");
        }
        return toResponses(List.of(r), true).getFirst();
    }

    /** scope: mine (default), team (my reports; HR everyone), queue (waiting for me), all (HR). */
    @Transactional(readOnly = true)
    List<LeaveRequestResponse> list(String scope, Status status) {
        CurrentUser u = CurrentUser.get();
        List<LeaveRequest> found = switch (scope == null ? "mine" : scope) {
            case "mine" -> requests.findByEmployeeIdOrderByStartDateDesc(u.requireEmployeeId());
            case "team" -> u.isHr() ? requests.findAllByOrderByStartDateDesc()
                    : u.employeeId() == null ? List.of()
                    : requests.findByEmployeeIdInOrderByStartDateDesc(
                    employees.findByManagerId(u.employeeId()).stream().map(Employee::getId).toList());
            case "queue" -> {
                List<LeaveRequest> pending = requests.findByStatusOrderByCreatedAt(Status.PENDING);
                Map<UUID, Employee> people = employeesById(pending);
                yield pending.stream().filter(r -> !u.isSelf(r.employeeId) && canDecide(r, people.get(r.employeeId), u)).toList();
            }
            case "all" -> {
                if (!u.isHr()) throw ApiException.forbidden();
                yield requests.findAllByOrderByStartDateDesc();
            }
            default -> throw ApiException.badRequest("scope must be mine, team, queue or all");
        };
        if (status != null) found = found.stream().filter(r -> r.status == status).toList();
        return toResponses(found, false);
    }

    @Transactional(readOnly = true)
    List<CalendarEntry> calendar(LocalDate from, LocalDate to, UUID departmentId) {
        if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) > 400) {
            throw ApiException.badRequest("Range must be 0 to 400 days");
        }
        CurrentUser u = CurrentUser.get();
        List<Employee> people;
        if (u.isHr()) {
            people = employees.findByStatusNotOrderByFirstName(EmployeeStatus.EXITED);
        } else {
            // Everyone sees their department; managers also their reports.
            Employee me = employeeService.require(u.requireEmployeeId());
            Set<Employee> set = new HashSet<>(employees.findByManagerId(me.getId()));
            set.add(me);
            if (me.getDepartmentId() != null) set.addAll(employees.findByDepartmentId(me.getDepartmentId()));
            people = new ArrayList<>(set);
        }
        if (departmentId != null) people = people.stream().filter(p -> departmentId.equals(p.getDepartmentId())).toList();
        Map<UUID, Employee> byId = people.stream().collect(Collectors.toMap(Employee::getId, Function.identity()));
        Map<UUID, LeaveType> typeById = typesById();
        if (byId.isEmpty()) return List.of();
        return requests.findInRange(byId.keySet(), EnumSet.of(Status.APPROVED, Status.PENDING), from, to).stream()
                .filter(r -> {
                    Employee e = byId.get(r.employeeId);
                    // Peers only see approved leave.
                    return r.status == Status.APPROVED || u.isHr() || u.isSelf(e.getId()) || EmployeeService.isDirectReport(e, u);
                })
                .map(r -> {
                    Employee e = byId.get(r.employeeId);
                    boolean showType = u.isHr() || u.isSelf(e.getId()) || EmployeeService.isDirectReport(e, u);
                    LeaveType t = typeById.get(r.leaveTypeId);
                    return new CalendarEntry(r.getId(), e.getId(), e.displayName(), e.getDepartmentId(), r.startDate,
                            r.endDate, r.startHalf, r.endHalf, r.status, showType ? t.code : null, showType ? t.color : null);
                })
                .sorted((a, b) -> a.startDate().compareTo(b.startDate())).toList();
    }

    // ---------- Accrual ----------

    /** Accrual for a closed month plus this year's grants. Idempotent: running twice adds nothing (LV-03). */
    @Transactional
    public AccrualResult runAccrual(UUID orgId, YearMonth period) {
        int accrued = ledger.accrue(orgId, period.toString(), period.atDay(15));
        int granted = ledger.grant(orgId, String.valueOf(period.plusMonths(1).getYear()));
        return new AccrualResult(period.toString(), accrued, granted);
    }

    @Transactional
    AccrualResult runAccrualForMyOrg(YearMonth period) {
        Organization org = org();
        if (!period.isBefore(YearMonth.from(org.today()))) {
            throw ApiException.badRequest("Accrual runs for a month that has ended");
        }
        AccrualResult result = runAccrual(org.getId(), period);
        audit.record("leave.accrual", "organization", org.getId(), result.toString());
        return result;
    }

    // ---------- Internals ----------

    private Evaluation evaluate(Employee e, LeaveType t, LeaveRequestInput in, UUID excludeId, Organization org) {
        List<Issue> errors = new ArrayList<>();
        List<Issue> warnings = new ArrayList<>();
        List<Step> chain = chain(t, e);
        if (in.endDate().isBefore(in.startDate())) {
            errors.add(new Issue("VALIDATION_FAILED", "The end date is before the start date"));
            return new Evaluation(BigDecimal.ZERO, null, errors, warnings, chain);
        }
        if (ChronoUnit.DAYS.between(in.startDate(), in.endDate()) > 366) {
            errors.add(new Issue("VALIDATION_FAILED", "A request can cover at most a year"));
            return new Evaluation(BigDecimal.ZERO, null, errors, warnings, chain);
        }
        Set<LocalDate> holidayDates = holidays.findByDateBetweenOrderByDate(in.startDate(), in.endDate()).stream()
                .map(Holiday::getDate).collect(Collectors.toSet());
        var schedule = schedules.forEmployee(e.getId());
        BigDecimal days = LeaveRules.countDays(in.startDate(), in.endDate(), in.startHalf(), in.endHalf(),
                d -> schedule.apply(d).works(d), holidayDates, t.countsWeekends, t.countsHolidays);

        if (days.signum() == 0) errors.add(new Issue("LEAVE_NO_WORKING_DAYS", "Those dates have no working days"));
        if (!t.active) errors.add(new Issue("LEAVE_NOT_ELIGIBLE", t.name + " is no longer offered"));
        if (!e.getStatus().isEmployed()) errors.add(new Issue("LEAVE_NOT_ELIGIBLE", "Leave can be requested once employment has started"));
        if (e.getStatus() == EmployeeStatus.PROBATION && !t.allowDuringProbation) {
            errors.add(new Issue("LEAVE_NOT_ELIGIBLE", t.name + " can't be taken during probation"));
        }
        if (requests.overlaps(e.getId(), excludeId, EnumSet.of(Status.PENDING, Status.APPROVED), in.startDate(), in.endDate())) {
            errors.add(new Issue("LEAVE_OVERLAP", "These dates overlap leave you already have"));
        }

        BigDecimal available = null;
        if (!t.unlimited) {
            List<LeaveRequest> pending = requests.findByEmployeeIdAndStatus(e.getId(), Status.PENDING).stream()
                    .filter(r -> !r.getId().equals(excludeId)).toList();
            available = balance(t, ledger.findByEmployeeIdAndLeaveTypeIdOrderByCreatedAt(e.getId(), t.getId()), pending,
                    org.today().getYear()).available();
            BigDecimal floor = t.allowNegative ? t.maxNegative.negate() : BigDecimal.ZERO;
            if (available.subtract(days).compareTo(floor) < 0) {
                errors.add(new Issue("LEAVE_INSUFFICIENT_BALANCE",
                        "You have " + available.stripTrailingZeros().toPlainString() + " days available"));
            }
        }

        long noticeDays = ChronoUnit.DAYS.between(org.today(), in.startDate());
        if (noticeDays < 0) {
            warnings.add(new Issue("PAST_DATES", "This leave starts in the past"));
        } else if (noticeDays < t.minNoticeDays) {
            warnings.add(new Issue("SHORT_NOTICE", t.name + " needs " + t.minNoticeDays + " days' notice"));
        }
        if (in.startDate().getYear() != in.endDate().getYear()) {
            warnings.add(new Issue("CROSSES_LEAVE_YEAR", "This leave crosses into a new leave year"));
        }
        if (clash(e, in, excludeId, org)) {
            warnings.add(new Issue("TEAM_CLASH", "More than " + org.getMaxConcurrentOutPct() + "% of the department would be away on some of these days"));
        }
        return new Evaluation(days, available, errors, warnings, chain);
    }

    /** LV-12: on any day, people away (approved or pending, including this one) over department headcount above the limit. */
    private boolean clash(Employee e, LeaveRequestInput in, UUID excludeId, Organization org) {
        if (e.getDepartmentId() == null) return false;
        List<Employee> dept = employees.findByDepartmentId(e.getDepartmentId()).stream()
                .filter(p -> p.getStatus().isEmployed()).toList();
        if (dept.size() < 2) return false;
        List<LeaveRequest> away = requests.findInRange(dept.stream().map(Employee::getId).toList(),
                List.of(Status.APPROVED, Status.PENDING), in.startDate(), in.endDate()).stream()
                .filter(r -> !r.getId().equals(excludeId) && !r.employeeId.equals(e.getId())).toList();
        for (LocalDate d = in.startDate(); !d.isAfter(in.endDate()); d = d.plusDays(1)) {
            LocalDate day = d;
            long out = away.stream().filter(r -> !day.isBefore(r.startDate) && !day.isAfter(r.endDate)).map(r -> r.employeeId).distinct().count() + 1;
            if (out * 100 > (long) org.getMaxConcurrentOutPct() * dept.size()) return true;
        }
        return false;
    }

    /** LV-14. With no manager, a manager step goes to HR (LV-15). */
    private static List<Step> chain(LeaveType t, Employee e) {
        boolean hasManager = e.getManagerId() != null;
        return switch (t.approvalChain) {
            case HR -> List.of(Step.HR);
            case MANAGER -> List.of(hasManager ? Step.MANAGER : Step.HR);
            case MANAGER_HR -> hasManager ? List.of(Step.MANAGER, Step.HR) : List.of(Step.HR);
        };
    }

    private static Step nextStep(LeaveRequest r) {
        List<Step> steps = Arrays.stream(r.chain.split(",")).map(Step::valueOf).toList();
        int i = steps.indexOf(r.currentStep);
        return i + 1 < steps.size() ? steps.get(i + 1) : null;
    }

    /** LV-16: the manager step is the direct manager's (or any Org Admin's); the HR step any HR or Org Admin's. */
    private boolean canDecide(LeaveRequest r, Employee e, CurrentUser u) {
        if (r.status != Status.PENDING || u.isSelf(r.employeeId)) return false;
        if (r.currentStep == Step.HR) return u.isHr();
        return EmployeeService.isDirectReport(e, u) || u.isAdmin() || u.isSelf(approverFor(e)) || (approverFor(e) == null && u.isHr());
    }

    private static void close(LeaveRequest r, Status status) {
        r.status = status;
        r.currentStep = null;
        r.decidedAt = Instant.now();
    }

    private List<LeaveRequestResponse> toResponses(List<LeaveRequest> list, boolean withApprovals) {
        CurrentUser u = CurrentUser.get();
        Map<UUID, Employee> people = employeesById(list);
        Map<UUID, LeaveType> typeById = typesById();
        LocalDate today = list.isEmpty() ? null : org().today();
        return list.stream().map(r -> {
            Employee e = people.get(r.employeeId);
            LeaveType t = typeById.get(r.leaveTypeId);
            boolean canCancel = u.isSelf(r.employeeId)
                    && (r.status == Status.PENDING || (r.status == Status.APPROVED && r.startDate.isAfter(today)));
            List<ApprovalResponse> steps = withApprovals
                    ? approvals.findByRequestIdOrderByDecidedAt(r.getId()).stream().map(ApprovalResponse::of).toList() : null;
            return new LeaveRequestResponse(r.getId(), r.employeeId, e == null ? null : e.displayName(), t.getId(), t.code,
                    t.name, r.startDate, r.endDate, r.startHalf, r.endHalf, r.days, r.reason, r.relieverId, r.handover,
                    r.status, r.currentStep, r.createdAt, r.decidedAt, steps,
                    new Permissions(e != null && canDecide(r, e, u), canCancel));
        }).toList();
    }

    private Map<UUID, Employee> employeesById(List<LeaveRequest> list) {
        Set<UUID> ids = list.stream().map(r -> r.employeeId).collect(Collectors.toSet());
        return ids.isEmpty() ? Map.of() : employees.findByIdIn(ids).stream()
                .collect(Collectors.toMap(Employee::getId, Function.identity()));
    }

    private Map<UUID, LeaveType> typesById() {
        return types.findAll().stream().collect(Collectors.toMap(LeaveType::getId, Function.identity()));
    }

    private LeaveType type(UUID id) {
        return TenantEntity.owned(types.findById(id), "Leave type");
    }

    private LeaveRequest request(UUID id) {
        return requests.findInOrg(id).orElseThrow(() -> ApiException.notFound("Leave request"));
    }

    private Organization org() {
        return orgs.require(CurrentUser.get().orgId());
    }
}
