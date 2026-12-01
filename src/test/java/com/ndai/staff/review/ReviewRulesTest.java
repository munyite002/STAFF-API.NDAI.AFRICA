package com.ndai.staff.review;

import com.ndai.staff.review.ReviewRules.Criterion;
import com.ndai.staff.review.ReviewRules.Definition;
import com.ndai.staff.review.ReviewRules.Inputs;
import com.ndai.staff.review.ReviewRules.Result;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReviewRulesTest {

    private static final Definition TECH = ReviewRules.techTemplate();

    private static Inputs in(int expected, int present, int withNotice, int noNotice) {
        return new Inputs(BigDecimal.valueOf(expected), BigDecimal.valueOf(present), withNotice, noNotice);
    }

    private static Map<String, Integer> scores(int reliability, int delivery, int code, int initiative, int teamwork) {
        return Map.of("reliability", reliability, "delivery", delivery, "code_quality", code, "initiative", initiative, "teamwork", teamwork);
    }

    @Test
    void tech_template_is_valid() {
        assertEquals(List.of(), ReviewRules.validate(TECH));
    }

    @Test
    void RV_01_to_05_november_row_2_gives_72_meets_expectations() {
        Result r = ReviewRules.compute(TECH, in(21, 18, 1, 2), scores(4, 4, 4, 3, 4));
        assertEquals(3, r.attendanceScore());
        assertEquals(72, r.finalScore());
        assertEquals("Meets expectations", r.rating());
        assertEquals(List.of(), r.flags());
        assertEquals(new BigDecimal("85.7"), r.attendancePct());
    }

    @Test
    void november_row_3_gives_76() {
        Result r = ReviewRules.compute(TECH, in(21, 19, 1, 1), scores(4, 3, 3, 4, 5));
        assertEquals(4, r.attendanceScore());
        assertEquals(76, r.finalScore());
        assertEquals("Meets expectations", r.rating());
    }

    @Test
    void november_row_4_gives_66_needs_improvement_with_written_warning_flag() {
        Result r = ReviewRules.compute(TECH, in(21, 16, 1, 4), scores(3, 4, 4, 4, 4));
        assertEquals(2, r.attendanceScore());
        assertEquals(66, r.finalScore());
        assertEquals("Needs improvement", r.rating());
        assertEquals(List.of("Written warning"), r.flags());
        assertTrue(r.actions().contains("PIP_30"));
        assertTrue(r.actions().contains("WARNING"));
    }

    @Test
    void RV_03_rounds_half_away_from_zero() {
        // Two criteria, 50% each: (4 x 50 + 4.05...) can't be made with whole scores, so use weights 50.5 / 49.5.
        List<Criterion> c = List.of(new Criterion("a", "A", new BigDecimal("50.5"), "MANUAL", null, null),
                new Criterion("b", "B", new BigDecimal("49.5"), "MANUAL", null, null));
        // (5 x 50.5 + 3 x 49.5) / 5 = (252.5 + 148.5) / 5 = 80.2 -> 80
        assertEquals(80, ReviewRules.finalScore(Map.of("a", 5, "b", 3), c));
        // (4 x 50.5 + 4 x 49.5) / 5 = 80 exactly; (5 x 49.5 + 3 x 50.5)/5 = (247.5+151.5)/5 = 79.8 -> 80
        assertEquals(80, ReviewRules.finalScore(Map.of("a", 3, "b", 5), c));
        List<Criterion> half = List.of(new Criterion("a", "A", new BigDecimal("62.5"), "MANUAL", null, null),
                new Criterion("b", "B", new BigDecimal("37.5"), "MANUAL", null, null));
        // (4 x 62.5 + 5 x 37.5) / 5 = (250 + 187.5) / 5 = 87.5 -> 88
        assertEquals(88, ReviewRules.finalScore(Map.of("a", 4, "b", 5), half));
    }

    @Test
    void RV_03_incomplete_review_has_no_final_score_but_still_flags() {
        Result r = ReviewRules.compute(TECH, in(21, 15, 0, 5), Map.of("reliability", 3));
        assertNull(r.finalScore());
        assertNull(r.rating());
        assertEquals(List.of("Written warning"), r.flags());
    }

    @Test
    void RV_02_no_expected_days_means_no_attendance_score() {
        assertNull(ReviewRules.attendanceScore(in(0, 0, 0, 0), TECH.attendanceBands()));
    }

    @Test
    void RV_06_template_at_95_percent_is_refused() {
        List<Criterion> criteria = new ArrayList<>(TECH.criteria());
        Criterion last = criteria.removeLast();
        criteria.add(new Criterion(last.key(), last.label(), new BigDecimal("5"), last.type(), null, null));
        Definition d = new Definition(TECH.attendanceSource(), TECH.attendanceBands(), criteria, TECH.bands(), TECH.flags(), TECH.excel());
        assertTrue(ReviewRules.validate(d).stream().anyMatch(e -> e.contains("total exactly 100")));
    }

    @Test
    void RV_06_bands_must_start_at_zero_and_increase() {
        Definition d = new Definition(TECH.attendanceSource(), TECH.attendanceBands(), TECH.criteria(),
                List.of(new ReviewRules.Band(10, "A", null, List.of()), new ReviewRules.Band(5, "B", null, List.of())),
                List.of(), null);
        List<String> errors = ReviewRules.validate(d);
        assertTrue(errors.contains("Rating bands must start at 0"));
        assertTrue(errors.contains("Rating bands must strictly increase"));
    }
}
