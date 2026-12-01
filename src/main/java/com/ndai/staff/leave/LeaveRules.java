package com.ndai.staff.leave;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Set;

/** Pure leave rules: no Spring, no database, unit-tested in LeaveRulesTest. */
final class LeaveRules {

    private static final BigDecimal HALF = new BigDecimal("0.5");

    private LeaveRules() {
    }

    /**
     * LV-08: working days between start and end inclusive. Non-working days and holidays are skipped unless the
     * leave type counts them. A half day on the first or last day takes off 0.5; a single day can be halved once.
     */
    static BigDecimal countDays(LocalDate start, LocalDate end, boolean startHalf, boolean endHalf,
                                Set<DayOfWeek> workDays, Set<LocalDate> holidays,
                                boolean countsWeekends, boolean countsHolidays) {
        return countDays(start, end, startHalf, endHalf, d -> workDays.contains(d.getDayOfWeek()), holidays, countsWeekends, countsHolidays);
    }

    /** Same, with the schedule in force on each day (schedules are effective-dated per person). */
    static BigDecimal countDays(LocalDate start, LocalDate end, boolean startHalf, boolean endHalf,
                                java.util.function.Predicate<LocalDate> isWorkDay, Set<LocalDate> holidays,
                                boolean countsWeekends, boolean countsHolidays) {
        BigDecimal days = BigDecimal.ZERO;
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
            if (!countsWeekends && !isWorkDay.test(d)) continue;
            if (!countsHolidays && holidays.contains(d)) continue;
            boolean half = (d.equals(start) && startHalf) || (d.equals(end) && endHalf);
            days = days.add(half ? HALF : BigDecimal.ONE);
        }
        return days;
    }

    /** Adjustments come in steps of 0.5 (LV-22). */
    static boolean isHalfStep(BigDecimal days) {
        return days.multiply(BigDecimal.TWO).stripTrailingZeros().scale() <= 0;
    }
}
