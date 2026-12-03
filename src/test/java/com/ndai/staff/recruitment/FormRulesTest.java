package com.ndai.staff.recruitment;

import com.ndai.staff.common.ApiException;
import com.ndai.staff.recruitment.FormRules.Form;
import com.ndai.staff.recruitment.FormRules.Knockout;
import com.ndai.staff.recruitment.FormRules.Question;
import com.ndai.staff.recruitment.FormRules.Range;
import com.ndai.staff.recruitment.FormRules.Scoring;
import com.ndai.staff.recruitment.FormRules.Type;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FormRulesTest {

    private static Question nairobi() {
        return new Question("nairobiOffice", "Can you work from our Nairobi office?", Type.YES_NO, null, true, null, false,
                new Knockout("EQ", true), new Scoring(Map.of("Yes", 5), null), null);
    }

    private static Question reactYears() {
        return new Question("reactYears", "Years of React experience", Type.NUMBER, null, true, null, false,
                new Knockout("GTE", 2), new Scoring(null, List.of(new Range(2, 5), new Range(5, 10))), null);
    }

    @Test
    void knockoutsFailOnWrongOrMissingAnswers() {
        Form form = new Form(List.of(nairobi(), reactYears()));
        assertEquals(List.of(), FormRules.failedKnockouts(form, Map.of("nairobiOffice", true, "reactYears", 3.0)));
        assertEquals(List.of("Can you work from our Nairobi office?"),
                FormRules.failedKnockouts(form, Map.of("nairobiOffice", false, "reactYears", 3.0)));
        assertEquals(List.of("Years of React experience"), FormRules.failedKnockouts(form, Map.of("nairobiOffice", true)));
    }

    @Test
    void screeningPointsUseBestRangeAndOptionPoints() {
        Form form = new Form(List.of(nairobi(), reactYears()));
        assertArrayEquals(new int[]{15, 15}, FormRules.screeningPoints(form, Map.of("nairobiOffice", true, "reactYears", 6.0)));
        assertArrayEquals(new int[]{5, 15}, FormRules.screeningPoints(form, Map.of("nairobiOffice", false, "reactYears", 2.0)));
    }

    @Test
    void cleanRejectsBadAnswersAndDropsUnknownKeys() {
        Form form = new Form(List.of(nairobi(), reactYears()));
        Map<String, Object> in = new HashMap<>(Map.of("nairobiOffice", "yes", "reactYears", "4", "sneaky", "x"));
        assertEquals(Map.of("nairobiOffice", true, "reactYears", 4.0), FormRules.clean(form, in));
        ApiException e = assertThrows(ApiException.class, () -> FormRules.clean(form, Map.of("reactYears", "lots")));
        assertEquals("VALIDATION_FAILED", e.code());
    }

    /** RULE: with applications, questions can only be hidden, not deleted or retyped. */
    @Test
    void lockedFormsOnlyHideQuestions() {
        Form before = new Form(List.of(nairobi(), reactYears()));
        Question hidden = new Question("reactYears", "Years of React experience", Type.NUMBER, null, true, null, true, null, null, null);
        assertDoesNotThrow(() -> FormRules.checkEvolution(before, new Form(List.of(nairobi(), hidden))));
        assertEquals("FORM_LOCKED", assertThrows(ApiException.class,
                () -> FormRules.checkEvolution(before, new Form(List.of(nairobi())))).code());
        Question retyped = new Question("reactYears", "Years of React experience", Type.SHORT_TEXT, null, true, null, false, null, null, null);
        assertEquals("FORM_LOCKED", assertThrows(ApiException.class,
                () -> FormRules.checkEvolution(before, new Form(List.of(nairobi(), retyped)))).code());
    }

    @Test
    void sensitiveQuestionsAreRefused() {
        Question gender = new Question("gender", "Gender", Type.SINGLE_SELECT, null, false, List.of("F", "M"), false, null, null, null);
        assertEquals("FORM_INVALID", assertThrows(ApiException.class,
                () -> FormRules.validate(new Form(List.of(gender)), List.of())).code());
        Question dob = new Question("born", "Your date of birth", Type.DATE, null, false, null, false, null, null, null);
        assertThrows(ApiException.class, () -> FormRules.validate(new Form(List.of(dob)), List.of()));
        assertDoesNotThrow(() -> FormRules.validate(FormRules.defaultForm(), List.of("react")));
    }

    @Test
    void skillsQuestionGetsTheJobsSkills() {
        Form saved = FormRules.validate(FormRules.defaultForm(), List.of("react", "docker"));
        Question skills = saved.questions().stream().filter(q -> q.type() == Type.SKILLS).findFirst().orElseThrow();
        assertEquals(List.of("react", "docker"), skills.options());
    }
}
