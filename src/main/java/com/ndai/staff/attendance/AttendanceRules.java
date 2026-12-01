package com.ndai.staff.attendance;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/** Pure attendance rules: no Spring, no database, unit-tested in AttendanceRulesTest. */
final class AttendanceRules {

    private AttendanceRules() {
    }

    enum DayStatus {
        NOT_EMPLOYED, WEEKEND, HOLIDAY, ON_LEAVE, PRESENT, HALF_DAY,
        /** Approved remote or field work: counts as present (AT-12). */ REMOTE,
        ABSENT_WITH_NOTICE, ABSENT_NO_NOTICE,
        /** Today, nothing recorded yet. */ EXPECTED,
        /** A later date. */ UPCOMING
    }

    enum Leave { NONE, HALF, FULL }

    record Settings(ZoneId zone, Set<DayOfWeek> workDays, LocalTime start, int graceMinutes, int halfDayMinutes) {
    }

    record PunchView(Instant ts, boolean in) {
    }

    /**
     * noticeSubmittedAt: when the absence notice reached the server (Instant.EPOCH once HR reclassified it as with notice).
     * overrideStatus: an approved correction's status, which wins over everything else (AT-18).
     */
    record DayInput(LocalDate date, boolean employed, boolean holiday, Leave leave, List<PunchView> punches,
                    Instant noticeSubmittedAt, boolean remote, DayStatus overrideStatus) {
        DayInput(LocalDate date, boolean employed, boolean holiday, Leave leave, List<PunchView> punches, Instant noticeSubmittedAt) {
            this(date, employed, holiday, leave, punches, noticeSubmittedAt, false, null);
        }
    }

    record DayResult(LocalDate date, DayStatus status, boolean late, boolean half, boolean missingOut,
                     LocalTime firstIn, LocalTime lastOut, Integer workedMinutes) {
        static DayResult of(LocalDate date, DayStatus status) {
            return new DayResult(date, status, false, false, false, null, null, null);
        }
    }

    record MonthSummary(BigDecimal expectedDays, BigDecimal presentDays, int absentWithNotice, int absentNoNotice,
                        int lateDays, BigDecimal attendancePct) {
    }

    /**
     * AT-11 order: not employed, non-working day, holiday, full-day leave, presence, absent with notice,
     * absent without notice. Dates after today are UPCOMING; today with nothing yet is EXPECTED (AT-15).
     */
    static DayResult classify(DayInput in, Settings s, LocalDate today) {
        LocalDate date = in.date();
        if (in.overrideStatus() != null) return DayResult.of(date, in.overrideStatus());
        if (!in.employed()) return DayResult.of(date, DayStatus.NOT_EMPLOYED);
        if (!s.workDays().contains(date.getDayOfWeek())) return DayResult.of(date, DayStatus.WEEKEND);
        if (in.holiday()) return DayResult.of(date, DayStatus.HOLIDAY);
        if (in.leave() == Leave.FULL) return DayResult.of(date, DayStatus.ON_LEAVE);
        boolean halfLeave = in.leave() == Leave.HALF;

        List<LocalTime> ins = in.punches().stream().filter(PunchView::in).map(p -> local(p.ts(), s.zone()))
                .sorted().toList();
        if (!ins.isEmpty()) {
            LocalTime firstIn = ins.getFirst();
            LocalTime lastOut = in.punches().stream().filter(p -> !p.in()).map(p -> local(p.ts(), s.zone()))
                    .filter(t -> t.isAfter(firstIn)).max(Comparator.naturalOrder()).orElse(null);
            Integer worked = lastOut == null ? null : (int) Duration.between(firstIn, lastOut).toMinutes();
            // AT-13: 08:15 is on time with 15 minutes' grace, 08:16 is late.
            boolean late = firstIn.truncatedTo(ChronoUnit.MINUTES).isAfter(s.start().plusMinutes(s.graceMinutes()));
            boolean missingOut = lastOut == null && date.isBefore(today);
            DayStatus status = !halfLeave && worked != null && worked < s.halfDayMinutes() ? DayStatus.HALF_DAY : DayStatus.PRESENT;
            return new DayResult(date, status, late, halfLeave, missingOut, firstIn, lastOut, worked);
        }

        if (in.remote()) return new DayResult(date, DayStatus.REMOTE, false, halfLeave, false, null, null, null);
        if (date.isAfter(today)) return DayResult.of(date, DayStatus.UPCOMING);
        // AT-09: "with notice" only if the server received it before the scheduled start of that day.
        Instant startOfDay = LocalDateTime.of(date, s.start()).atZone(s.zone()).toInstant();
        if (in.noticeSubmittedAt() != null && in.noticeSubmittedAt().isBefore(startOfDay)) {
            return new DayResult(date, DayStatus.ABSENT_WITH_NOTICE, false, halfLeave, false, null, null, null);
        }
        if (date.equals(today)) return DayResult.of(date, DayStatus.EXPECTED);
        return new DayResult(date, DayStatus.ABSENT_NO_NOTICE, false, halfLeave, false, null, null, null);
    }

    /**
     * AT-19: expected = working days less holidays, approved leave and days not employed (a half day of leave
     * counts 0.5). Present counts a half-day as 0.5. pct = present / expected, null when nothing was expected.
     */
    static MonthSummary summarize(List<DayResult> days) {
        BigDecimal half = new BigDecimal("0.5");
        BigDecimal expected = BigDecimal.ZERO;
        BigDecimal present = BigDecimal.ZERO;
        int withNotice = 0, noNotice = 0, late = 0;
        for (DayResult d : days) {
            BigDecimal weight = d.half() ? half : BigDecimal.ONE;
            switch (d.status()) {
                case PRESENT, REMOTE -> {
                    expected = expected.add(weight);
                    present = present.add(weight);
                }
                case HALF_DAY -> {
                    expected = expected.add(BigDecimal.ONE);
                    present = present.add(half);
                }
                case ABSENT_WITH_NOTICE -> {
                    expected = expected.add(weight);
                    withNotice++;
                }
                case ABSENT_NO_NOTICE -> {
                    expected = expected.add(weight);
                    noNotice++;
                }
                default -> {
                }
            }
            if (d.late()) late++;
        }
        BigDecimal pct = expected.signum() == 0 ? null
                : present.multiply(BigDecimal.valueOf(100)).divide(expected, 1, RoundingMode.HALF_UP);
        return new MonthSummary(expected, present, withNotice, noNotice, late, pct);
    }

    private static LocalTime local(Instant ts, ZoneId zone) {
        return ts.atZone(zone).toLocalTime().truncatedTo(ChronoUnit.SECONDS);
    }
}
