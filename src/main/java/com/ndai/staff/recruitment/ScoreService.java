package com.ndai.staff.recruitment;

import com.ndai.staff.common.Json;
import com.ndai.staff.recruitment.MatchScorer.Inputs;
import com.ndai.staff.recruitment.MatchScorer.Requirements;
import com.ndai.staff.recruitment.MatchScorer.Result;
import com.ndai.staff.recruitment.MatchScorer.Weights;
import com.ndai.staff.recruitment.RecruitmentRecords.Application;
import com.ndai.staff.recruitment.RecruitmentRecords.FormRepo;
import com.ndai.staff.recruitment.RecruitmentRecords.Job;
import com.ndai.staff.recruitment.RecruitmentRecords.JobForm;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Knockouts and match score for one application, stored with the breakdown and scoring version (spec 5). */
@Component
class ScoreService {

    static final Duration AUTO_REJECT_HOLD = Duration.ofHours(48);

    private final FormRepo forms;

    ScoreService(FormRepo forms) {
        this.forms = forms;
    }

    static Map<String, Object> answers(Application a) {
        return Json.read(a.answers, new TypeReference<Map<String, Object>>() {
        });
    }

    static Requirements requirements(Job j) {
        Requirements r = Json.read(j.requirements, Requirements.class);
        return r == null ? Requirements.empty() : r;
    }

    static Weights weights(Job j) {
        return Json.read(j.scoringWeights, Weights.class);
    }

    FormRules.Form form(Job j, int version) {
        return forms.findByJobIdAndVersion(j.getId(), version).map(f -> Json.read(f.definition, FormRules.Form.class))
                .orElseGet(() -> new FormRules.Form(List.of()));
    }

    FormRules.Form latestForm(Job j) {
        return forms.findFirstByJobIdOrderByVersionDesc(j.getId()).map(f -> Json.read(f.definition, FormRules.Form.class))
                .orElseGet(FormRules::defaultForm);
    }

    int latestVersion(Job j) {
        return forms.findFirstByJobIdOrderByVersionDesc(j.getId()).map(f -> f.version).orElse(0);
    }

    JobForm latest(Job j) {
        return forms.findFirstByJobIdOrderByVersionDesc(j.getId()).orElse(null);
    }

    /** Recomputes eligibility, score, bucket and breakdown. Uses the form version the candidate answered. */
    void score(Application a, Job j, String candidateLocation, Map<String, List<String>> dictionary) {
        FormRules.Form form = form(j, a.formVersion);
        Map<String, Object> ans = answers(a);
        List<String> failed = FormRules.failedKnockouts(form, ans);
        boolean wasEligible = "ELIGIBLE".equals(a.eligibility);
        a.eligibility = failed.isEmpty() ? "ELIGIBLE" : "NOT_ELIGIBLE";
        a.knockoutFailures = failed.isEmpty() ? null : Json.write(failed);
        if (failed.isEmpty()) {
            a.autoRejectAt = null;
        } else if (j.autoRejectKnockouts && (wasEligible || a.autoRejectAt == null)) {
            a.autoRejectAt = Instant.now().plus(AUTO_REJECT_HOLD);
        }
        int[] points = FormRules.screeningPoints(form, ans);
        Set<String> checklist = new HashSet<>(FormRules.skillNames(ans.get("skills")));
        Inputs in = new Inputs(checklist, a.cvText, number(ans.get("yearsExperience")), string(ans.get("educationLevel")),
                string(ans.get("fieldOfStudy")), candidateLocation, bool(ans.get("willingToRelocate")), points[0], points[1],
                j.workplaceType, Json.read(j.locations, new TypeReference<List<String>>() {
                }));
        Result r = MatchScorer.score(requirements(j), weights(j), dictionary, in, j.requirementsVersion);
        a.matchScore = r.score();
        a.matchBucket = r.bucket();
        a.matchBreakdown = Json.write(r);
        a.scoringVersion = r.version();
    }

    /** Skills the candidate evidently has, for talent-pool search. */
    static List<String> foundSkills(Application a) {
        if (a.matchBreakdown == null) return List.of();
        Result r = Json.read(a.matchBreakdown, Result.class);
        return java.util.stream.Stream.concat(r.requiredSkills().stream(), r.niceToHave().stream())
                .filter(e -> e.score() > 0).map(MatchScorer.SkillEvidence::skill).distinct().toList();
    }

    private static Double number(Object o) {
        if (o == null) return null;
        try {
            return FormRules.number(o);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String string(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static Boolean bool(Object o) {
        return o == null ? null : Boolean.TRUE.equals(o) || "true".equalsIgnoreCase(String.valueOf(o)) || "yes".equalsIgnoreCase(String.valueOf(o));
    }
}
