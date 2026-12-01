package com.ndai.staff.attendance;

import com.ndai.staff.attendance.AttendanceRecords.ClosedPeriodRepository;
import com.ndai.staff.attendance.AttendanceRecords.MonthSnapshot;
import com.ndai.staff.attendance.AttendanceRecords.MonthSnapshotRepository;
import com.ndai.staff.attendance.AttendanceRules.MonthSummary;
import com.ndai.staff.employee.Employee;
import com.ndai.staff.org.Organization;
import com.ndai.staff.org.OrganizationRepository;
import com.ndai.staff.security.CurrentUser;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Attendance totals for reviews, payroll gate and reports. Closed months come from the stored snapshot,
 * open months are worked out live and marked provisional (RV-20). One path, so every page agrees (RP-11).
 */
@Component
public class AttendanceTotals {

    public record Totals(BigDecimal expectedDays, BigDecimal presentDays, int absentWithNotice, int absentNoNotice,
                         int lateDays, boolean closed) {

        static Totals empty() {
            return new Totals(BigDecimal.ZERO, BigDecimal.ZERO, 0, 0, 0, true);
        }

        Totals plus(BigDecimal expected, BigDecimal present, int withNotice, int noNotice, int late, boolean monthClosed) {
            return new Totals(expectedDays.add(expected), presentDays.add(present), absentWithNotice + withNotice,
                    absentNoNotice + noNotice, lateDays + late, closed && monthClosed);
        }
    }

    private final AttendanceService attendance;
    private final ClosedPeriodRepository closedPeriods;
    private final MonthSnapshotRepository snapshots;
    private final OrganizationRepository orgs;

    AttendanceTotals(AttendanceService attendance, ClosedPeriodRepository closedPeriods, MonthSnapshotRepository snapshots,
                     OrganizationRepository orgs) {
        this.attendance = attendance;
        this.closedPeriods = closedPeriods;
        this.snapshots = snapshots;
        this.orgs = orgs;
    }

    public boolean isClosed(YearMonth period) {
        return closedPeriods.findByPeriod(period.toString()).isPresent();
    }

    /** Sum over every month touching [from, to]. closed is true only if all of those months are closed. */
    public Map<UUID, Totals> forRange(List<Employee> people, LocalDate from, LocalDate to) {
        Organization org = orgs.require(CurrentUser.get().orgId());
        Map<UUID, Totals> out = new HashMap<>();
        people.forEach(e -> out.put(e.getId(), Totals.empty()));
        for (YearMonth m = YearMonth.from(from); !m.isAfter(YearMonth.from(to)); m = m.plusMonths(1)) {
            if (isClosed(m)) {
                for (MonthSnapshot s : snapshots.findByPeriod(m.toString())) {
                    out.computeIfPresent(s.employeeId, (k, t) -> t.plus(s.expectedDays, s.presentDays, s.absentWithNotice,
                            s.absentNoNotice, s.lateDays, true));
                }
            } else {
                Map<UUID, MonthSummary> live = attendance.summarize(people, m, org);
                for (var e : live.entrySet()) {
                    MonthSummary s = e.getValue();
                    out.computeIfPresent(e.getKey(), (k, t) -> t.plus(s.expectedDays(), s.presentDays(), s.absentWithNotice(),
                            s.absentNoNotice(), s.lateDays(), false));
                }
                // People not employed that month still make the range provisional.
                for (Employee e : people) out.computeIfPresent(e.getId(), (k, t) -> t.plus(BigDecimal.ZERO, BigDecimal.ZERO, 0, 0, 0, false));
            }
        }
        return out;
    }
}
