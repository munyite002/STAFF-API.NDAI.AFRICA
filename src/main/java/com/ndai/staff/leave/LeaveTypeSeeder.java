package com.ndai.staff.leave;

import com.ndai.staff.leave.LeaveRepositories.LeaveTypeRepository;
import com.ndai.staff.leave.LeaveType.ApprovalChain;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.UUID;

/** Kenya defaults for a new org (spec 5.1). All editable afterwards. */
@Component
public class LeaveTypeSeeder {

    private final LeaveTypeRepository types;

    LeaveTypeSeeder(LeaveTypeRepository types) {
        this.types = types;
    }

    /** Runs at signup, before anyone is signed in to the org, so it sets organization_id itself. */
    public void seedKenya(UUID orgId) {
        // D-17: 21 days a year = 1.75 a month (Employment Act minimum).
        save(orgId, type("Annual leave", "ANNUAL", "#2563eb", 100, "1.75", null, false, false, 0, false));
        // SPEC-ASSUMPTION: 7 days full + 7 days half pay is one 14-day pool; the pay split isn't tracked yet (D-03).
        save(orgId, type("Sick leave", "SICK", "#dc2626", 100, null, "14", false, false, 0, true));
        save(orgId, type("Maternity leave", "MATERNITY", "#db2777", 100, null, null, true, true, 7, true));
        save(orgId, type("Paternity leave", "PATERNITY", "#7c3aed", 100, null, null, true, true, 0, true));
        save(orgId, type("Compassionate leave", "COMPASSIONATE", "#0d9488", 100, null, "5", false, false, 0, true));
        save(orgId, type("Unpaid leave", "UNPAID", "#6b7280", 0, null, null, true, false, 0, true));
    }

    private void save(UUID orgId, LeaveType t) {
        t.assignOrg(orgId);
        types.save(t);
    }

    private static LeaveType type(String name, String code, String color, int paidPct, String monthly, String yearly,
                                  boolean unlimited, boolean countsWeekends, int minNotice, boolean duringProbation) {
        LeaveType t = new LeaveType();
        t.name = name;
        t.code = code;
        t.color = color;
        t.paidPct = paidPct;
        t.monthlyAccrual = monthly == null ? null : new BigDecimal(monthly);
        t.yearlyGrant = yearly == null ? null : new BigDecimal(yearly);
        t.unlimited = unlimited;
        t.countsWeekends = countsWeekends;
        t.countsHolidays = countsWeekends;
        t.minNoticeDays = minNotice;
        t.allowDuringProbation = duringProbation;
        t.approvalChain = ApprovalChain.MANAGER_HR;
        return t;
    }
}
