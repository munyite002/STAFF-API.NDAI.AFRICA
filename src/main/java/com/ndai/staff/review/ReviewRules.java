package com.ndai.staff.review;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Pure review scoring (spec 7.3): no Spring, no database. Unit-tested in ReviewRulesTest. */
public final class ReviewRules {

    private ReviewRules() {
    }

    // ---------- Template definition (stored as JSON) ----------

    /** attendanceSource: SYSTEM, UPLOAD or SYSTEM_WITH_OVERRIDE (RV-20). */
    public record Definition(String attendanceSource, AttendanceBands attendanceBands, List<Criterion> criteria,
                             List<Band> bands, List<Flag> flags, Excel excel) {
    }

    /** pct: attendance fraction at or above min gives score (A). noNotice: absences at or below max give score (B). */
    public record AttendanceBands(List<PctBand> pct, List<NoNoticeBand> noNotice) {
    }

    public record PctBand(BigDecimal min, int score) {
    }

    public record NoNoticeBand(int max, int score) {
    }

    /** weight is a percentage with up to 2 decimals (RV-08). type: MANUAL or AUTO_ATTENDANCE. */
    public record Criterion(String key, String label, BigDecimal weight, String type, String guidance, List<String> descriptors) {
        boolean auto() {
            return "AUTO_ATTENDANCE".equals(type);
        }
    }

    /** actions: WARNING, PIP_30, RECOGNITION. */
    public record Band(int min, String rating, String outcome, List<String> actions) {
    }

    /** field: expected_days, days_present, absent_with_notice, absent_no_notice, attendance_pct, final_score or a criterion key. */
    public record Flag(String field, String op, BigDecimal value, String label, String action) {
    }

    /** Excel sheet name and extra header aliases per field or criterion key. */
    public record Excel(String sheet, Map<String, List<String>> columns) {
    }

    public record Inputs(BigDecimal expectedDays, BigDecimal presentDays, Integer absentWithNotice, Integer absentNoNotice) {
        /** Attendance as a fraction, or null with nothing expected. */
        BigDecimal pct() {
            if (expectedDays == null || presentDays == null || expectedDays.signum() == 0) return null;
            return presentDays.divide(expectedDays, 6, RoundingMode.HALF_UP);
        }
    }

    public record Result(Integer attendanceScore, Map<String, Integer> scores, Integer finalScore, String rating,
                         String outcome, List<String> flags, Set<String> actions, BigDecimal attendancePct) {
    }

    static final Set<String> SOURCES = Set.of("SYSTEM", "UPLOAD", "SYSTEM_WITH_OVERRIDE");
    static final Set<String> ACTIONS = Set.of("WARNING", "PIP_30", "RECOGNITION");
    static final Set<String> OPS = Set.of(">=", ">", "<=", "<", "==");
    static final Set<String> INPUT_FIELDS = Set.of("expected_days", "days_present", "absent_with_notice", "absent_no_notice",
            "attendance_pct", "final_score");

    /** RV-06: a template saves only if it passes every check here. Empty list means valid. */
    public static List<String> validate(Definition d) {
        List<String> errors = new ArrayList<>();
        if (d == null) return List.of("Template definition is required");
        if (d.attendanceSource() == null || !SOURCES.contains(d.attendanceSource())) {
            errors.add("attendanceSource must be SYSTEM, UPLOAD or SYSTEM_WITH_OVERRIDE");
        }
        List<Criterion> criteria = d.criteria() == null ? List.of() : d.criteria();
        if (criteria.isEmpty()) errors.add("Add at least one criterion");
        Set<String> keys = new HashSet<>(), labels = new HashSet<>();
        BigDecimal total = BigDecimal.ZERO;
        int autos = 0;
        for (Criterion c : criteria) {
            if (c.key() == null || !c.key().matches("^[a-z][a-z0-9_]{0,39}$")) errors.add("Criterion key '" + c.key() + "' must be lowercase letters, digits or _");
            else if (!keys.add(c.key())) errors.add("Criterion key '" + c.key() + "' is used twice");
            if (c.label() == null || c.label().isBlank()) errors.add("Every criterion needs a label");
            else if (!labels.add(c.label().trim().toLowerCase())) errors.add("Criterion label '" + c.label() + "' is used twice");
            if (c.weight() == null || c.weight().signum() <= 0) errors.add("Criterion '" + c.key() + "' needs a weight above 0");
            else if (c.weight().stripTrailingZeros().scale() > 2) errors.add("Weights have at most 2 decimal places");
            else total = total.add(c.weight());
            if (!"MANUAL".equals(c.type()) && !"AUTO_ATTENDANCE".equals(c.type())) errors.add("Criterion type is MANUAL or AUTO_ATTENDANCE");
            if (c.auto()) autos++;
        }
        if (total.compareTo(BigDecimal.valueOf(100)) != 0) errors.add("Weights must total exactly 100 (now " + total.stripTrailingZeros().toPlainString() + ")");
        if (autos > 1) errors.add("Only one criterion can be AUTO_ATTENDANCE");
        if (autos == 1) {
            AttendanceBands ab = d.attendanceBands();
            if (ab == null || ab.pct() == null || ab.pct().isEmpty() || ab.noNotice() == null || ab.noNotice().isEmpty()) {
                errors.add("An attendance criterion needs attendanceBands (pct and noNotice)");
            } else {
                for (PctBand b : ab.pct()) if (b.score() < 1 || b.score() > 5 || b.min() == null) errors.add("Attendance bands score 1 to 5");
                for (NoNoticeBand b : ab.noNotice()) if (b.score() < 1 || b.score() > 5 || b.max() < 0) errors.add("Attendance bands score 1 to 5");
            }
        }
        List<Band> bands = d.bands() == null ? List.of() : d.bands();
        if (bands.isEmpty() || bands.getFirst().min() != 0) errors.add("Rating bands must start at 0");
        for (int i = 1; i < bands.size(); i++) {
            if (bands.get(i).min() <= bands.get(i - 1).min()) errors.add("Rating bands must strictly increase");
        }
        for (Band b : bands) {
            if (b.rating() == null || b.rating().isBlank()) errors.add("Every band needs a rating label");
            if (b.actions() != null) for (String a : b.actions()) if (!ACTIONS.contains(a)) errors.add("Unknown band action " + a);
        }
        for (Flag f : d.flags() == null ? List.<Flag>of() : d.flags()) {
            if (f.field() == null || !(INPUT_FIELDS.contains(f.field()) || keys.contains(f.field()))) errors.add("Unknown flag field " + f.field());
            if (f.op() == null || !OPS.contains(f.op())) errors.add("Flag operator must be one of " + OPS);
            if (f.value() == null) errors.add("Flag needs a value");
            if (f.label() == null || f.label().isBlank()) errors.add("Flag needs a label");
            if (f.action() != null && !ACTIONS.contains(f.action())) errors.add("Unknown flag action " + f.action());
        }
        return errors.stream().distinct().toList();
    }

    /** RV-02: min(A, B) from the template's thresholds. No expected days means no score. */
    public static Integer attendanceScore(Inputs in, AttendanceBands bands) {
        BigDecimal pct = in.pct();
        if (pct == null || in.absentNoNotice() == null || bands == null) return null;
        int a = bands.pct().stream().sorted(Comparator.comparing(PctBand::min).reversed())
                .filter(b -> pct.compareTo(b.min()) >= 0).map(PctBand::score).findFirst().orElse(1);
        int b = bands.noNotice().stream().sorted(Comparator.comparingInt(NoNoticeBand::max))
                .filter(x -> in.absentNoNotice() <= x.max()).map(NoNoticeBand::score).findFirst().orElse(1);
        return Math.min(a, b);
    }

    /**
     * RV-03: round(sum(score x weight) / 5), weights in percent, half away from zero (Excel ROUND): 80.5 is 81.
     * Null unless every criterion has a score.
     */
    public static Integer finalScore(Map<String, Integer> scores, List<Criterion> criteria) {
        BigDecimal sum = BigDecimal.ZERO;
        for (Criterion c : criteria) {
            Integer s = scores.get(c.key());
            if (s == null) return null;
            sum = sum.add(c.weight().multiply(BigDecimal.valueOf(s)));
        }
        return sum.divide(BigDecimal.valueOf(5), 0, RoundingMode.HALF_UP).intValueExact();
    }

    /** RV-04: the band with the highest minimum at or below the score. */
    public static Band band(Integer finalScore, List<Band> bands) {
        if (finalScore == null) return null;
        return bands.stream().filter(b -> b.min() <= finalScore).max(Comparator.comparingInt(Band::min)).orElse(null);
    }

    /** RV-05: flags test raw inputs, whatever the score, even on an incomplete review. */
    public static List<Flag> flags(Definition d, Inputs in, Map<String, Integer> scores, Integer finalScore) {
        List<Flag> hit = new ArrayList<>();
        for (Flag f : d.flags() == null ? List.<Flag>of() : d.flags()) {
            BigDecimal v = switch (f.field()) {
                case "expected_days" -> in.expectedDays();
                case "days_present" -> in.presentDays();
                case "absent_with_notice" -> in.absentWithNotice() == null ? null : BigDecimal.valueOf(in.absentWithNotice());
                case "absent_no_notice" -> in.absentNoNotice() == null ? null : BigDecimal.valueOf(in.absentNoNotice());
                case "attendance_pct" -> in.pct() == null ? null : in.pct().multiply(BigDecimal.valueOf(100));
                case "final_score" -> finalScore == null ? null : BigDecimal.valueOf(finalScore);
                default -> scores.get(f.field()) == null ? null : BigDecimal.valueOf(scores.get(f.field()));
            };
            if (v == null) continue;
            int c = v.compareTo(f.value());
            boolean match = switch (f.op()) {
                case ">=" -> c >= 0;
                case ">" -> c > 0;
                case "<=" -> c <= 0;
                case "<" -> c < 0;
                default -> c == 0;
            };
            if (match) hit.add(f);
        }
        return hit;
    }

    /** Everything derived, recomputed from inputs and the template for app and import alike (RV-01). */
    public static Result compute(Definition d, Inputs in, Map<String, Integer> manualScores) {
        Map<String, Integer> scores = new LinkedHashMap<>();
        Integer att = null;
        for (Criterion c : d.criteria()) {
            if (c.auto()) {
                att = attendanceScore(in, d.attendanceBands());
                if (att != null) scores.put(c.key(), att);
            } else if (manualScores != null && manualScores.get(c.key()) != null) {
                scores.put(c.key(), manualScores.get(c.key()));
            }
        }
        Integer fin = finalScore(scores, d.criteria());
        Band band = band(fin, d.bands());
        List<Flag> flags = flags(d, in, scores, fin);
        Set<String> actions = new LinkedHashSet<>();
        if (band != null && band.actions() != null) actions.addAll(band.actions());
        flags.stream().map(Flag::action).filter(a -> a != null).forEach(actions::add);
        BigDecimal pct = in.pct() == null ? null : in.pct().multiply(BigDecimal.valueOf(100)).setScale(1, RoundingMode.HALF_UP);
        return new Result(att, scores, fin, band == null ? null : band.rating(), band == null ? null : band.outcome(),
                flags.stream().map(Flag::label).toList(), actions, pct);
    }

    /** The Tech template from the November scoresheet (spec 7.2). Seeded for every new org. */
    public static Definition techTemplate() {
        return new Definition("SYSTEM_WITH_OVERRIDE",
                new AttendanceBands(
                        List.of(new PctBand(new BigDecimal("0.95"), 5), new PctBand(new BigDecimal("0.90"), 4),
                                new PctBand(new BigDecimal("0.85"), 3), new PctBand(new BigDecimal("0.75"), 2),
                                new PctBand(BigDecimal.ZERO, 1)),
                        List.of(new NoNoticeBand(0, 5), new NoNoticeBand(1, 4), new NoNoticeBand(2, 3), new NoNoticeBand(4, 2),
                                new NoNoticeBand(999, 1))),
                List.of(
                        new Criterion("attendance", "Attendance", new BigDecimal("25"), "AUTO_ATTENDANCE",
                                "95%+ of expected days present and no absences without notice", null),
                        new Criterion("reliability", "Reliability & communication", new BigDecimal("20"), "MANUAL",
                                "Always gives notice in advance, quick to respond, gives updates without being chased", null),
                        new Criterion("delivery", "Delivery", new BigDecimal("20"), "MANUAL",
                                "Met all deadlines on the last projects, finished tasks fully", null),
                        new Criterion("code_quality", "Code quality", new BigDecimal("10"), "MANUAL",
                                "Clean, tested code; reviews others' code well", null),
                        new Criterion("initiative", "Initiative & learning", new BigDecimal("15"), "MANUAL",
                                "Finished a course, or delivered an internal tool, demo or merged PR during idle time", null),
                        new Criterion("teamwork", "Teamwork", new BigDecimal("10"), "MANUAL",
                                "Helps others, shares knowledge, lifts the team", null)),
                List.of(
                        new Band(0, "Unsatisfactory", "Written warning plus a 30-day improvement plan", List.of("WARNING", "PIP_30")),
                        new Band(50, "Needs improvement", "30-day improvement plan with weekly check-ins", List.of("PIP_30")),
                        new Band(70, "Meets expectations", "Normal pay, with agreed actions for next period", List.of()),
                        new Band(85, "Exceeds expectations", "Written recognition; consider for lead roles", List.of("RECOGNITION"))),
                List.of(new Flag("absent_no_notice", ">=", new BigDecimal("3"), "Written warning", "WARNING")),
                new Excel("Scores", Map.of("employee", List.of("Developer", "Employee", "Name", "Staff"))));
    }
}
