package com.ndai.staff.leave;

import com.ndai.staff.leave.LeaveRecords.EntryType;
import com.ndai.staff.leave.LeaveRecords.LedgerEntry;
import com.ndai.staff.leave.LeaveRepositories.LeaveRequestRepository;
import com.ndai.staff.leave.LeaveRepositories.LeaveTypeRepository;
import com.ndai.staff.leave.LeaveRepositories.LedgerRepository;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** Read-only leave figures for other modules (exits, reports, dashboards). One query path, so pages agree (RP-11). */
@Component
public class LeaveBalances {

    private final LeaveTypeRepository types;
    private final LedgerRepository ledger;
    private final LeaveRequestRepository requests;

    LeaveBalances(LeaveTypeRepository types, LedgerRepository ledger, LeaveRequestRepository requests) {
        this.types = types;
        this.ledger = ledger;
        this.requests = requests;
    }

    /** Annual leave available (balance minus pending) for one person; zero if the org has no ANNUAL type. */
    public BigDecimal annualAvailable(UUID employeeId) {
        return types.findAll().stream().filter(t -> "ANNUAL".equals(t.code)).findFirst().map(t -> {
            BigDecimal total = ledger.findByEmployeeIdAndLeaveTypeIdOrderByCreatedAt(employeeId, t.getId()).stream()
                    .map(l -> l.days).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal pending = requests.findByEmployeeIdAndStatus(employeeId, LeaveRequest.Status.PENDING).stream()
                    .filter(r -> r.leaveTypeId.equals(t.getId())).map(r -> r.days).reduce(BigDecimal.ZERO, BigDecimal::add);
            return total.subtract(pending);
        }).orElse(BigDecimal.ZERO);
    }

    /** Days taken (net of refunds) per person within [fromPeriod, toPeriod] for one type code, or all types if null. */
    public BigDecimal takenBetween(UUID employeeId, String fromPeriod, String toPeriod, String code) {
        List<UUID> typeIds = types.findAll().stream().filter(t -> code == null || code.equals(t.code)).map(LeaveType::getId).toList();
        return ledger.findByEmployeeIdOrderByCreatedAt(employeeId).stream()
                .filter(l -> typeIds.contains(l.leaveTypeId))
                .filter(l -> l.entryType == EntryType.TAKEN || l.entryType == EntryType.REFUND)
                .filter(l -> l.period.length() == 7 && l.period.compareTo(fromPeriod) >= 0 && l.period.compareTo(toPeriod) <= 0)
                .map(l -> l.days).reduce(BigDecimal.ZERO, BigDecimal::add).negate();
    }

    /** Unpaid (paid % = 0) approved leave days in [from, to] for one person, for the payroll gate. */
    public BigDecimal unpaidDays(UUID employeeId, java.time.LocalDate from, java.time.LocalDate to) {
        List<UUID> unpaid = types.findAll().stream().filter(t -> t.paidPct == 0).map(LeaveType::getId).toList();
        if (unpaid.isEmpty()) return BigDecimal.ZERO;
        return requests.findInRange(List.of(employeeId), List.of(LeaveRequest.Status.APPROVED), from, to).stream()
                .filter(r -> unpaid.contains(r.leaveTypeId))
                .map(r -> r.days).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Sum of every ledger row for annual leave, per person: the leave liability report. */
    public BigDecimal annualBalance(UUID employeeId) {
        return types.findAll().stream().filter(t -> "ANNUAL".equals(t.code)).findFirst()
                .map(t -> ledger.findByEmployeeIdAndLeaveTypeIdOrderByCreatedAt(employeeId, t.getId()).stream()
                        .map(l -> l.days).reduce(BigDecimal.ZERO, BigDecimal::add))
                .orElse(BigDecimal.ZERO);
    }
}
