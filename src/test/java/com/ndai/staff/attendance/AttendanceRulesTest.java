package com.ndai.staff.attendance;

import com.ndai.staff.attendance.AttendanceRules.DayInput;
import com.ndai.staff.attendance.AttendanceRules.DayResult;
import com.ndai.staff.attendance.AttendanceRules.DayStatus;
import com.ndai.staff.attendance.AttendanceRules.Leave;
import com.ndai.staff.attendance.AttendanceRules.MonthSummary;
import com.ndai.staff.attendance.AttendanceRules.PunchView;
import com.ndai.staff.attendance.AttendanceRules.Settings;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AttendanceRulesTest {

    private static final ZoneId NAIROBI = ZoneId.of("Africa/Nairobi");
    private static final Settings S = new Settings(NAIROBI, EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY),
            LocalTime.of(8, 0), 15, 240);
    private static final LocalDate MON = LocalDate.parse("2026-11-16");
    private static final LocalDate TODAY = LocalDate.parse("2026-12-01");

    private static Instant at(LocalDate date, String time) {
        return LocalDateTime.of(date, LocalTime.parse(time)).atZone(NAIROBI).toInstant();
    }

    private static DayResult day(LocalDate date, List<PunchView> punches, Instant notice, Leave leave) {
        return AttendanceRules.classify(new DayInput(date, true, false, leave, punches, notice), S, TODAY);
    }

    @Test
    void AT_09_notice_counts_only_if_received_before_the_start_time() {
        assertEquals(DayStatus.ABSENT_WITH_NOTICE, day(MON, List.of(), at(MON, "07:55"), Leave.NONE).status());
        assertEquals(DayStatus.ABSENT_NO_NOTICE, day(MON, List.of(), at(MON, "08:00"), Leave.NONE).status());
        assertEquals(DayStatus.ABSENT_NO_NOTICE, day(MON, List.of(), at(MON, "08:10"), Leave.NONE).status());
    }

    @Test
    void AT_13_late_is_after_start_plus_grace() {
        var onTime = day(MON, List.of(new PunchView(at(MON, "08:15:59"), true), new PunchView(at(MON, "17:00"), false)), null, Leave.NONE);
        var late = day(MON, List.of(new PunchView(at(MON, "08:16"), true), new PunchView(at(MON, "17:00"), false)), null, Leave.NONE);
        assertFalse(onTime.late());
        assertTrue(late.late());
        assertEquals(DayStatus.PRESENT, late.status());
    }

    @Test
    void AT_12_short_day_is_a_half_day_and_no_clock_out_is_flagged() {
        var shortDay = day(MON, List.of(new PunchView(at(MON, "08:00"), true), new PunchView(at(MON, "11:00"), false)), null, Leave.NONE);
        assertEquals(DayStatus.HALF_DAY, shortDay.status());
        var noOut = day(MON, List.of(new PunchView(at(MON, "08:00"), true)), null, Leave.NONE);
        assertEquals(DayStatus.PRESENT, noOut.status());
        assertTrue(noOut.missingOut());
    }

    @Test
    void AT_11_order_not_employed_then_weekend_then_holiday_then_leave() {
        LocalDate sat = LocalDate.parse("2026-11-14");
        assertEquals(DayStatus.NOT_EMPLOYED, AttendanceRules.classify(
                new DayInput(sat, false, false, Leave.NONE, List.of(), null), S, TODAY).status());
        assertEquals(DayStatus.WEEKEND, day(sat, List.of(), null, Leave.NONE).status());
        assertEquals(DayStatus.HOLIDAY, AttendanceRules.classify(
                new DayInput(MON, true, true, Leave.FULL, List.of(), null), S, TODAY).status());
        assertEquals(DayStatus.ON_LEAVE, day(MON, List.of(), null, Leave.FULL).status());
    }

    @Test
    void AT_15_today_with_nothing_is_expected_and_later_days_are_upcoming() {
        assertEquals(DayStatus.EXPECTED, day(TODAY, List.of(), null, Leave.NONE).status());
        assertEquals(DayStatus.UPCOMING, day(TODAY.plusDays(1), List.of(), null, Leave.NONE).status());
    }

    @Test
    void AT_20_november_row_2_gives_18_of_21_and_85_7_percent() {
        List<DayResult> days = new ArrayList<>();
        for (int i = 0; i < 18; i++) days.add(new DayResult(MON, DayStatus.PRESENT, i < 2, false, false, null, null, 540));
        days.add(new DayResult(MON, DayStatus.ABSENT_WITH_NOTICE, false, false, false, null, null, null));
        days.add(new DayResult(MON, DayStatus.ABSENT_NO_NOTICE, false, false, false, null, null, null));
        days.add(new DayResult(MON, DayStatus.ABSENT_NO_NOTICE, false, false, false, null, null, null));
        days.add(new DayResult(MON, DayStatus.WEEKEND, false, false, false, null, null, null));
        days.add(new DayResult(MON, DayStatus.ON_LEAVE, false, false, false, null, null, null));
        MonthSummary m = AttendanceRules.summarize(days);
        assertEquals(new BigDecimal("21"), m.expectedDays());
        assertEquals(new BigDecimal("18"), m.presentDays());
        assertEquals(1, m.absentWithNotice());
        assertEquals(2, m.absentNoNotice());
        assertEquals(2, m.lateDays());
        assertEquals(new BigDecimal("85.7"), m.attendancePct());
    }

    @Test
    void AT_19_nothing_expected_gives_no_percentage() {
        assertNull(AttendanceRules.summarize(List.of()).attendancePct());
    }
}
