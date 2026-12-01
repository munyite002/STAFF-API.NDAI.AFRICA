package com.ndai.staff.leave;

import com.ndai.staff.audit.AuditService;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.TenantEntity;
import com.ndai.staff.employee.Employee;
import com.ndai.staff.employee.EmployeeRepository;
import com.ndai.staff.employee.EmployeeService;
import com.ndai.staff.leave.LeaveRecords.EntryType;
import com.ndai.staff.leave.LeaveRecords.LedgerEntry;
import com.ndai.staff.leave.LeaveRepositories.LeaveRequestRepository;
import com.ndai.staff.leave.LeaveRepositories.LeaveTypeRepository;
import com.ndai.staff.leave.LeaveRepositories.LedgerRepository;
import com.ndai.staff.org.Holiday;
import com.ndai.staff.org.OrgRepositories.HolidayRepository;
import com.ndai.staff.org.Organization;
import com.ndai.staff.org.OrganizationRepository;
import com.ndai.staff.security.CurrentUser;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotNull;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Delegations, iCal feeds, year-end rollover and holiday recounts. */
@Service
public class LeaveExtras {

    @Entity(name = "LeaveDelegation")
    @Table(name = "leave_delegations")
    static class Delegation extends TenantEntity {
        @Column(name = "delegator_id", nullable = false)
        UUID delegatorId;
        @Column(name = "delegate_id", nullable = false)
        UUID delegateId;
        @Column(name = "from_date", nullable = false)
        LocalDate fromDate;
        @Column(name = "to_date", nullable = false)
        LocalDate toDate;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    @Entity(name = "IcalToken")
    @Table(name = "ical_tokens")
    static class IcalToken extends TenantEntity {
        @Column(name = "employee_id", nullable = false)
        UUID employeeId;
        @Column(name = "token_hash", nullable = false)
        String tokenHash;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    interface DelegationRepo extends JpaRepository<Delegation, UUID> {
        @Query("select d from LeaveDelegation d where d.delegatorId = :delegator and d.fromDate <= :day and d.toDate >= :day")
        List<Delegation> findActive(UUID delegator, LocalDate day);

        List<Delegation> findByDelegatorIdOrderByFromDateDesc(UUID delegatorId);

        List<Delegation> findAllByOrderByFromDateDesc();

        default UUID activeDelegate(UUID delegator, LocalDate day) {
            return findActive(delegator, day).stream().map(d -> d.delegateId).findFirst().orElse(null);
        }
    }

    interface IcalRepo extends JpaRepository<IcalToken, UUID> {
        Optional<IcalToken> findByEmployeeId(UUID employeeId);

        /** Called before any org is known (public feed): token hashes are unique across orgs. */
        Optional<IcalToken> findByTokenHash(String tokenHash);
    }

    record DelegationInput(UUID delegatorId, @NotNull UUID delegateId, @NotNull LocalDate fromDate, @NotNull LocalDate toDate) {
    }

    record DelegationResponse(UUID id, UUID delegatorId, UUID delegateId, LocalDate fromDate, LocalDate toDate) {
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private final DelegationRepo delegations;
    private final IcalRepo icals;
    private final LeaveTypeRepository types;
    private final LedgerRepository ledger;
    private final LeaveRequestRepository requests;
    private final EmployeeService employeeService;
    private final EmployeeRepository employees;
    private final HolidayRepository holidays;
    private final OrganizationRepository orgs;
    private final AuditService audit;

    LeaveExtras(DelegationRepo delegations, IcalRepo icals, LeaveTypeRepository types, LedgerRepository ledger,
                LeaveRequestRepository requests, EmployeeService employeeService, EmployeeRepository employees,
                HolidayRepository holidays, OrganizationRepository orgs, AuditService audit) {
        this.delegations = delegations;
        this.icals = icals;
        this.types = types;
        this.ledger = ledger;
        this.requests = requests;
        this.employeeService = employeeService;
        this.employees = employees;
        this.holidays = holidays;
        this.orgs = orgs;
        this.audit = audit;
    }

    // ---------- Delegations ----------

    @Transactional(readOnly = true)
    List<DelegationResponse> listDelegations() {
        CurrentUser u = CurrentUser.get();
        List<Delegation> list = u.isHr() ? delegations.findAllByOrderByFromDateDesc()
                : delegations.findByDelegatorIdOrderByFromDateDesc(u.requireEmployeeId());
        return list.stream().map(LeaveExtras::delegation).toList();
    }

    /** Hand my approvals to someone for dates (HR can set one for anyone). */
    @Transactional
    DelegationResponse createDelegation(DelegationInput in) {
        CurrentUser u = CurrentUser.get();
        UUID delegator = in.delegatorId() != null ? in.delegatorId() : u.requireEmployeeId();
        if (!u.isSelf(delegator) && !u.isHr()) throw ApiException.forbidden();
        employeeService.require(delegator);
        employeeService.require(in.delegateId());
        if (delegator.equals(in.delegateId())) throw ApiException.badRequest("Pick someone else");
        if (in.toDate().isBefore(in.fromDate())) throw ApiException.badRequest("toDate is before fromDate");
        boolean overlaps = delegations.findByDelegatorIdOrderByFromDateDesc(delegator).stream()
                .anyMatch(d -> !d.toDate.isBefore(in.fromDate()) && !d.fromDate.isAfter(in.toDate()));
        if (overlaps) throw ApiException.conflict("DUPLICATE", "A delegation already covers some of these dates");
        Delegation d = new Delegation();
        d.delegatorId = delegator;
        d.delegateId = in.delegateId();
        d.fromDate = in.fromDate();
        d.toDate = in.toDate();
        delegations.save(d);
        audit.record("leave.delegation", "employee", delegator, in.fromDate() + ".." + in.toDate());
        return delegation(d);
    }

    @Transactional
    void deleteDelegation(UUID id) {
        CurrentUser u = CurrentUser.get();
        Delegation d = TenantEntity.owned(delegations.findById(id), "Delegation");
        if (!u.isSelf(d.delegatorId) && !u.isHr()) throw ApiException.notFound("Delegation");
        delegations.delete(d);
    }

    private static DelegationResponse delegation(Delegation d) {
        return new DelegationResponse(d.getId(), d.delegatorId, d.delegateId, d.fromDate, d.toDate);
    }

    // ---------- iCal (LV-24) ----------

    /** A new secret feed URL; any old one stops working. The token is shown once and stored hashed. */
    @Transactional
    String createIcalToken() {
        UUID me = CurrentUser.get().requireEmployeeId();
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        IcalToken t = icals.findByEmployeeId(me).orElseGet(() -> {
            IcalToken n = new IcalToken();
            n.employeeId = me;
            return n;
        });
        t.tokenHash = sha256(token);
        icals.save(t);
        return token;
    }

    @Transactional
    void revokeIcalToken() {
        icals.findByEmployeeId(CurrentUser.get().requireEmployeeId()).ifPresent(icals::delete);
    }

    /** Org and employee for a feed token, looked up before any org context exists. */
    Optional<CurrentUser> icalOwner(String token) {
        return icals.findByTokenHash(sha256(token)).map(t -> {
            UUID emp = t.employeeId;
            return new CurrentUser(null, null, t.getOrgId(), emp, Set.of(), CurrentUser.Kind.SYSTEM);
        });
    }

    /** My approved leave and the org's holidays; no reasons or leave types. Runs inside the owner's org context. */
    @Transactional(readOnly = true)
    String ical() {
        CurrentUser u = CurrentUser.get();
        Organization org = orgs.require(u.orgId());
        LocalDate from = org.today().minusMonths(3), to = org.today().plusMonths(12);
        DateTimeFormatter f = DateTimeFormatter.BASIC_ISO_DATE;
        StringBuilder sb = new StringBuilder("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//Ndai//Staff Portal//EN\r\nCALSCALE:GREGORIAN\r\n");
        for (LeaveRequest r : requests.findInRange(List.of(u.employeeId()), List.of(LeaveRequest.Status.APPROVED), from, to)) {
            sb.append("BEGIN:VEVENT\r\nUID:").append(r.getId()).append("@ndai\r\nDTSTAMP:").append(f.format(org.today())).append("T000000Z\r\n")
                    .append("DTSTART;VALUE=DATE:").append(f.format(r.startDate)).append("\r\nDTEND;VALUE=DATE:")
                    .append(f.format(r.endDate.plusDays(1))).append("\r\nSUMMARY:On leave\r\nEND:VEVENT\r\n");
        }
        for (Holiday h : holidays.findByDateBetweenOrderByDate(from, to)) {
            sb.append("BEGIN:VEVENT\r\nUID:").append(h.getId()).append("@ndai\r\nDTSTAMP:").append(f.format(org.today())).append("T000000Z\r\n")
                    .append("DTSTART;VALUE=DATE:").append(f.format(h.getDate())).append("\r\nDTEND;VALUE=DATE:")
                    .append(f.format(h.getDate().plusDays(1))).append("\r\nSUMMARY:").append(h.getName().replaceAll("[,;\\\\\\r\\n]", " "))
                    .append("\r\nEND:VEVENT\r\n");
        }
        return sb.append("END:VCALENDAR\r\n").toString();
    }

    // ---------- Year end (LV-07, D-01, D-02) ----------

    /**
     * Runs daily and is idempotent, so a missed day is caught up. On the leave year start (1 January):
     * carried days write a pair (-n closing the old year, +n opening the new: no net change), and anything over
     * the cap expires. After carry_forward_expiry_months, carried days not used since (carried first) expire.
     */
    @Transactional
    public void yearEnd() {
        Organization org = orgs.require(CurrentUser.get().orgId());
        LocalDate today = org.today();
        int year = today.getYear();
        String prev = String.valueOf(year - 1), cur = String.valueOf(year);
        YearMonth expiryMonth = YearMonth.of(year, 1).plusMonths(org.getCarryForwardExpiryMonths());
        boolean expiryDue = !YearMonth.from(today).isBefore(expiryMonth);
        List<LeaveType> accruing = types.findAll().stream().filter(t -> t.monthlyAccrual != null).toList();
        for (Employee e : employees.findAll()) {
            if (!e.getStatus().isEmployed()) continue;
            List<LedgerEntry> rows = ledger.findByEmployeeIdOrderByCreatedAt(e.getId());
            for (LeaveType t : accruing) {
                List<LedgerEntry> mine = rows.stream().filter(l -> l.leaveTypeId.equals(t.getId())).toList();
                boolean rolled = mine.stream().anyMatch(l -> (l.entryType == EntryType.CARRY_FORWARD || l.entryType == EntryType.EXPIRY)
                        && l.period.equals(prev));
                if (!rolled) {
                    // Balance at the end of last year: rows dated before this year.
                    BigDecimal balance = mine.stream().filter(l -> !l.period.startsWith(cur)).map(l -> l.days).reduce(BigDecimal.ZERO, BigDecimal::add);
                    if (balance.signum() > 0) {
                        BigDecimal carried = balance.min(org.getCarryForwardCap());
                        BigDecimal expired = balance.subtract(carried);
                        if (carried.signum() > 0) {
                            ledger.save(new LedgerEntry(e.getId(), t.getId(), EntryType.CARRY_FORWARD, carried.negate(), prev, null, "Closing " + prev, null));
                            ledger.save(new LedgerEntry(e.getId(), t.getId(), EntryType.CARRY_FORWARD, carried, cur, null, "Carried into " + cur, null));
                        }
                        if (expired.signum() > 0) {
                            ledger.save(new LedgerEntry(e.getId(), t.getId(), EntryType.EXPIRY, expired.negate(), prev, null, "Over the carry-forward cap", null));
                        }
                    }
                }
                if (expiryDue) {
                    BigDecimal carriedIn = mine.stream().filter(l -> l.entryType == EntryType.CARRY_FORWARD && l.period.equals(cur))
                            .map(l -> l.days).reduce(BigDecimal.ZERO, BigDecimal::add);
                    boolean done = mine.stream().anyMatch(l -> l.entryType == EntryType.EXPIRY && l.period.equals(expiryMonth.toString()));
                    if (carriedIn.signum() > 0 && !done) {
                        BigDecimal used = mine.stream().filter(l -> (l.entryType == EntryType.TAKEN || l.entryType == EntryType.REFUND)
                                && l.period.startsWith(cur) && l.period.compareTo(expiryMonth.toString()) < 0)
                                .map(l -> l.days).reduce(BigDecimal.ZERO, BigDecimal::add).negate();
                        BigDecimal expire = carriedIn.subtract(used).max(BigDecimal.ZERO);
                        if (expire.signum() > 0) {
                            ledger.save(new LedgerEntry(e.getId(), t.getId(), EntryType.EXPIRY, expire.negate(), expiryMonth.toString(), null,
                                    "Carried days expired", null));
                        }
                    }
                }
            }
        }
    }

    // ---------- Holidays (OR-06) ----------

    /** A holiday added, moved or removed: recount approved and pending leave covering the date, with ledger corrections. */
    @Transactional
    public void recountForDate(LocalDate date) {
        Organization org = orgs.require(CurrentUser.get().orgId());
        Set<java.time.DayOfWeek> workDays = org.workDaySet();
        List<UUID> everyone = employees.findAll().stream().map(Employee::getId).toList();
        if (everyone.isEmpty()) return;
        for (LeaveRequest r : requests.findInRange(everyone, List.of(LeaveRequest.Status.APPROVED, LeaveRequest.Status.PENDING), date, date)) {
            LeaveType t = types.findById(r.leaveTypeId).orElseThrow();
            if (t.countsHolidays) continue;
            Set<LocalDate> hol = holidays.findByDateBetweenOrderByDate(r.startDate, r.endDate).stream().map(Holiday::getDate).collect(Collectors.toSet());
            BigDecimal days = LeaveRules.countDays(r.startDate, r.endDate, r.startHalf, r.endHalf, workDays, hol, t.countsWeekends, false);
            BigDecimal diff = r.days.subtract(days);
            if (diff.signum() == 0) continue;
            if (r.status == LeaveRequest.Status.APPROVED) {
                ledger.save(new LedgerEntry(r.employeeId, r.leaveTypeId, diff.signum() > 0 ? EntryType.REFUND : EntryType.ADJUSTMENT, diff,
                        YearMonth.from(r.startDate).toString(), r.getId(), "Holiday change on " + date, CurrentUser.get().userId()));
            }
            r.days = days;
        }
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
