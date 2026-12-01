package com.ndai.staff.leave;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LeaveRulesTest {

    private static final Set<DayOfWeek> MON_FRI = EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY);

    private static BigDecimal count(String start, String end, boolean startHalf, boolean endHalf, Set<LocalDate> holidays,
                                    boolean countsWeekends) {
        return LeaveRules.countDays(LocalDate.parse(start), LocalDate.parse(end), startHalf, endHalf, MON_FRI, holidays,
                countsWeekends, countsWeekends);
    }

    @Test
    void LV_08_range_over_a_weekend_and_a_holiday_counts_working_days_only() {
        // Thu 10 Dec 2026 .. Tue 15 Dec 2026; Sat 12 Dec is Jamhuri Day anyway, Mon 14 Dec is a holiday here.
        BigDecimal days = count("2026-12-10", "2026-12-15", false, false, Set.of(LocalDate.parse("2026-12-14")), false);
        assertEquals(new BigDecimal("3"), days); // Thu, Fri, Tue
    }

    @Test
    void LV_08_half_days_take_off_half() {
        assertEquals(new BigDecimal("4.0"), count("2026-12-07", "2026-12-11", true, true, Set.of(), false));
        // A single day halved once is half a day, never zero.
        assertEquals(new BigDecimal("0.5"), count("2026-12-07", "2026-12-07", true, true, Set.of(), false));
    }

    @Test
    void LV_08_calendar_day_types_count_weekends_and_holidays() {
        assertEquals(new BigDecimal("14"), count("2026-12-01", "2026-12-14", false, false,
                Set.of(LocalDate.parse("2026-12-12")), true));
    }

    @Test
    void weekend_only_range_has_no_working_days() {
        assertEquals(0, count("2026-12-05", "2026-12-06", false, false, Set.of(), false).signum());
    }

    @Test
    void LV_22_adjustments_are_steps_of_half_a_day() {
        assertTrue(LeaveRules.isHalfStep(new BigDecimal("1.5")));
        assertTrue(LeaveRules.isHalfStep(new BigDecimal("-2")));
        assertFalse(LeaveRules.isHalfStep(new BigDecimal("1.25")));
    }
}
