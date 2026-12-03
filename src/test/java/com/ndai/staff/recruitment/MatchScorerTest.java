package com.ndai.staff.recruitment;

import com.ndai.staff.recruitment.MatchScorer.Inputs;
import com.ndai.staff.recruitment.MatchScorer.LocationRule;
import com.ndai.staff.recruitment.MatchScorer.Requirements;
import com.ndai.staff.recruitment.MatchScorer.RequiredSkill;
import com.ndai.staff.recruitment.MatchScorer.Result;
import com.ndai.staff.recruitment.MatchScorer.Weights;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The acceptance fixture from spec 10.1, plus the must-have cap (RULE). */
class MatchScorerTest {

    private static final Map<String, List<String>> DICT = MatchScorer.seedDictionary();

    private static final Requirements JOB = new Requirements("Bachelor's", List.of(), 3.0,
            List.of(new RequiredSkill("react", false), new RequiredSkill("typescript", true), new RequiredSkill("postgresql", false)),
            List.of("docker"), List.of(), List.of(), new LocationRule(List.of("Nairobi"), true));

    private static Result run(Set<String> checklist, String cv) {
        Inputs in = new Inputs(checklist, cv, 4.0, "Diploma", null, "Nairobi", false, 10, 10, "ONSITE", List.of("Nairobi"));
        return MatchScorer.score(JOB, Weights.defaults(), DICT, in, 1);
    }

    @Test
    void specFixtureScores83Strong() {
        Result r = run(Set.of("react", "typescript"),
                "Frontend developer\n3 years building React dashboards in TypeScript\nPostgres for reporting");
        assertEquals(83, r.score());
        assertEquals("STRONG", r.bucket());
        assertFalse(r.mustHaveMissing());
        assertEquals("v1.1", r.version());
        assertEquals(0.8, r.requiredSkills().get(2).score()); // PostgreSQL: CV only
        assertEquals("3 years building react dashboards in typescript", r.requiredSkills().get(0).cvLine());
    }

    @Test
    void missingMustHaveCapsAt59() {
        Result r = run(Set.of("react"), "Frontend developer\n3 years building React dashboards\nPostgres for reporting");
        assertTrue(r.mustHaveMissing());
        assertEquals(59, r.score());
        assertEquals("POSSIBLE", r.bucket());
    }

    @Test
    void wholeWordsOnly() {
        String cv = MatchScorer.normalize("I like reactive programming and Javanese food");
        assertNull(MatchScorer.findLine(cv, List.of("React")));
        assertNull(MatchScorer.findLine(cv, List.of("Java")));
        assertNotNull(MatchScorer.findLine(MatchScorer.normalize("Built APIs in Node.js and C++"), List.of("Node.js")));
        assertNotNull(MatchScorer.findLine(MatchScorer.normalize("Built APIs in Node.js and C++"), List.of("C++")));
    }

    @Test
    void remoteJobsIgnoreLocationAndOverqualificationIsNotPenalised() {
        Inputs in = new Inputs(Set.of("react", "typescript", "postgresql", "docker"), null, 15.0, "PhD", null, "Kisumu", false,
                0, 0, "REMOTE", List.of("Nairobi"));
        Result r = MatchScorer.score(JOB, Weights.defaults(), DICT, in, 2);
        // Checklist only = 0.8 per skill: 0.8 x 35 + 20 + 20 + 10 + 0.8 x 10 + 5 = 91
        assertEquals(91, r.score());
    }

    @Test
    void educationLevels() {
        assertTrue(MatchScorer.educationRank("Master's") > MatchScorer.educationRank("Bachelor's"));
        assertEquals(2, MatchScorer.educationRank("Diploma"));
        assertEquals(-1, MatchScorer.educationRank(null));
    }
}
