package com.ndai.staff.recruitment;

import com.ndai.staff.common.ApiException;
import org.springframework.http.HttpStatus;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Application form definitions (JSON, versioned per job) and the rules that read answers: validation, knockouts and
 * screening points. Pure: no Spring, no database.
 * <p>
 * Always-on core fields (first name, last name, email, phone, location, CV, privacy consent) are top-level fields of
 * the submit request, not questions. Everything else is a question; optional standard fields use the reserved keys
 * in {@link #STANDARD} so the match score can read them.
 */
final class FormRules {

    private FormRules() {
    }

    enum Type { SHORT_TEXT, LONG_TEXT, NUMBER, SINGLE_SELECT, MULTI_SELECT, YES_NO, DATE, URL, FILE, SKILLS }

    /** A knockout the answer must meet. ops: EQ, NEQ, GTE, LTE, IN (one of), INCLUDES (multi-select contains). */
    record Knockout(String op, Object value) {
    }

    /** Points for answers: per option label (selects, yes/no as "Yes"/"No"), or number ranges (best matching min). */
    record Scoring(Map<String, Integer> options, List<Range> ranges) {
    }

    record Range(double min, int points) {
    }

    /** One question. {@code hidden} keeps it for old applications but stops asking new applicants. */
    record Question(String key, String label, Type type, String helpText, boolean required, List<String> options,
                    boolean hidden, Knockout knockout, Scoring scoring, Boolean askYears) {
    }

    record Form(List<Question> questions) {
        List<Question> visible() {
            return questions == null ? List.of() : questions.stream().filter(q -> !q.hidden()).toList();
        }
    }

    /** Reserved keys for the optional standard fields, with their type. */
    static final Map<String, Type> STANDARD = Map.ofEntries(
            Map.entry("coverLetter", Type.LONG_TEXT), Map.entry("coverLetterFile", Type.FILE),
            Map.entry("linkedinUrl", Type.URL), Map.entry("portfolioUrl", Type.URL),
            Map.entry("currentEmployer", Type.SHORT_TEXT), Map.entry("currentTitle", Type.SHORT_TEXT),
            Map.entry("yearsExperience", Type.NUMBER), Map.entry("educationLevel", Type.SINGLE_SELECT),
            Map.entry("fieldOfStudy", Type.SHORT_TEXT), Map.entry("expectedSalary", Type.NUMBER),
            Map.entry("noticePeriod", Type.SHORT_TEXT), Map.entry("earliestStart", Type.DATE),
            Map.entry("willingToRelocate", Type.YES_NO), Map.entry("heardAbout", Type.SHORT_TEXT),
            Map.entry("referralCode", Type.SHORT_TEXT), Map.entry("skills", Type.SKILLS));

    /** Only HR and the hiring manager see these answers. */
    static final Set<String> PAY_KEYS = Set.of("expectedSalary", "noticePeriod");

    static final List<String> EDUCATION_LEVELS = List.of("KCSE", "Certificate", "Diploma", "Bachelor's", "Master's", "PhD");

    private static final Pattern KEY = Pattern.compile("^[a-zA-Z][a-zA-Z0-9_]{0,59}$");
    /** Screening must stay fair and minimal: these are collected only after an offer, on the employee profile. */
    private static final List<String> FORBIDDEN = List.of("date of birth", "dateofbirth", "birth date", "dob", "age",
            "gender", "sex", "marital", "religion", "tribe", "ethnic", "photo", "national id", "nationalid", "id number");

    /** The default form for a new job: the common optional fields. */
    static Form defaultForm() {
        return new Form(List.of(
                q("yearsExperience", "Total years of experience", Type.NUMBER, true),
                new Question("educationLevel", "Highest education level", Type.SINGLE_SELECT, null, true, EDUCATION_LEVELS,
                        false, null, null, null),
                q("fieldOfStudy", "Field of study", Type.SHORT_TEXT, false),
                new Question("skills", "Which of these skills do you have?", Type.SKILLS, null, false, List.of(), false, null,
                        null, true),
                q("linkedinUrl", "LinkedIn profile", Type.URL, false),
                q("expectedSalary", "Expected monthly salary (KES)", Type.NUMBER, false),
                q("noticePeriod", "Notice period", Type.SHORT_TEXT, false),
                new Question("willingToRelocate", "Are you willing to relocate?", Type.YES_NO, null, false, null, false, null,
                        null, null),
                q("coverLetter", "Cover letter", Type.LONG_TEXT, false)));
    }

    private static Question q(String key, String label, Type type, boolean required) {
        return new Question(key, label, type, null, required, null, false, null, null, null);
    }

    // ---------- Validating a definition ----------

    /** Checks a definition before saving; fills SKILLS options from the job's skills. Returns the stored form. */
    static Form validate(Form form, List<String> jobSkills) {
        if (form == null || form.questions() == null) throw invalid("The form needs a questions list");
        if (form.questions().size() > 60) throw invalid("A form can have at most 60 questions");
        Set<String> keys = new HashSet<>();
        List<Question> out = new ArrayList<>();
        for (Question q : form.questions()) {
            if (q.key() == null || !KEY.matcher(q.key()).matches()) throw invalid("Question keys are letters, digits and _: " + q.key());
            if (!keys.add(q.key())) throw invalid("Duplicate question key: " + q.key());
            if (q.type() == null) throw invalid("Question " + q.key() + " needs a type");
            if (q.label() == null || q.label().isBlank() || q.label().length() > 255) throw invalid("Question " + q.key() + " needs a label");
            Type standard = STANDARD.get(q.key());
            if (standard != null && standard != q.type()) throw invalid(q.key() + " is a standard field of type " + standard);
            String text = (q.key() + " " + q.label()).toLowerCase(Locale.ROOT);
            for (String word : FORBIDDEN) {
                if (Pattern.compile("\\b" + Pattern.quote(word) + "\\b").matcher(text).find()
                        || q.key().equalsIgnoreCase(word.replace(" ", ""))) {
                    throw invalid("Don't ask for " + word + " on an application. Collect it after an offer, on the employee profile");
                }
            }
            List<String> options = q.options();
            if (q.type() == Type.SKILLS) options = jobSkills;
            if ((q.type() == Type.SINGLE_SELECT || q.type() == Type.MULTI_SELECT) && (options == null || options.isEmpty())) {
                throw invalid("Question " + q.key() + " needs options");
            }
            if (q.knockout() != null) checkKnockout(q);
            if (q.scoring() != null && q.type() != Type.SINGLE_SELECT && q.type() != Type.MULTI_SELECT
                    && q.type() != Type.YES_NO && q.type() != Type.NUMBER) {
                throw invalid("Only selects, yes/no and numbers can be scored: " + q.key());
            }
            out.add(new Question(q.key(), q.label().trim(), q.type(), q.helpText(), q.required(), options, q.hidden(),
                    q.knockout(), q.scoring(), q.askYears()));
        }
        return new Form(out);
    }

    private static void checkKnockout(Question q) {
        Set<String> ops = switch (q.type()) {
            case YES_NO -> Set.of("EQ", "NEQ");
            case NUMBER -> Set.of("EQ", "NEQ", "GTE", "LTE");
            case SINGLE_SELECT -> Set.of("EQ", "NEQ", "IN");
            case MULTI_SELECT, SKILLS -> Set.of("INCLUDES");
            default -> Set.of();
        };
        String op = q.knockout().op() == null ? "" : q.knockout().op().toUpperCase(Locale.ROOT);
        if (!ops.contains(op) || q.knockout().value() == null) {
            throw invalid("Knockout on " + q.key() + " must use one of " + ops + " with a value");
        }
    }

    /**
     * RULE: once a job has applications, questions can't be deleted or change type; hide them instead.
     */
    static void checkEvolution(Form previous, Form next) {
        Map<String, Type> nextTypes = new LinkedHashMap<>();
        for (Question q : next.questions()) nextTypes.put(q.key(), q.type());
        for (Question q : previous.questions()) {
            Type t = nextTypes.get(q.key());
            if (t == null) {
                throw ApiException.conflict("FORM_LOCKED", "This job has applications: hide \"" + q.label() + "\" instead of deleting it");
            }
            if (t != q.type()) {
                throw ApiException.conflict("FORM_LOCKED", "This job has applications: \"" + q.label() + "\" can't change type");
            }
        }
    }

    // ---------- Reading answers ----------

    /**
     * Validates answers against the visible questions and returns the cleaned map (unknown keys dropped). FILE answers are
     * upload ids, checked by the caller. Throws 400 VALIDATION_FAILED with errors per question key.
     */
    static Map<String, Object> clean(Form form, Map<String, Object> answers) {
        Map<String, Object> in = answers == null ? Map.of() : answers;
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, String> errors = new LinkedHashMap<>();
        for (Question q : form.visible()) {
            Object v = in.get(q.key());
            if (blank(v)) {
                if (q.required()) errors.put(q.key(), "Required");
                continue;
            }
            try {
                out.put(q.key(), coerce(q, v));
            } catch (IllegalArgumentException e) {
                errors.put(q.key(), e.getMessage());
            }
        }
        if (!errors.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Some answers need fixing").withDetails(errors);
        }
        return out;
    }

    private static Object coerce(Question q, Object v) {
        return switch (q.type()) {
            case SHORT_TEXT -> text(v, 255);
            case LONG_TEXT -> text(v, 5000);
            case FILE -> text(v, 64);
            case URL -> {
                String s = text(v, 500);
                if (!s.matches("(?i)^https?://\\S+$")) throw new IllegalArgumentException("Enter a full link starting with https://");
                yield s;
            }
            case NUMBER -> {
                double d = number(v);
                if (d < 0 || d > 1_000_000_000) throw new IllegalArgumentException("Enter a number from 0");
                yield d;
            }
            case YES_NO -> {
                if (v instanceof Boolean b) yield b;
                String s = String.valueOf(v).trim().toLowerCase(Locale.ROOT);
                if (s.equals("yes") || s.equals("true")) yield true;
                if (s.equals("no") || s.equals("false")) yield false;
                throw new IllegalArgumentException("Answer yes or no");
            }
            case DATE -> {
                try {
                    yield LocalDate.parse(String.valueOf(v)).toString();
                } catch (DateTimeParseException e) {
                    throw new IllegalArgumentException("Use a date like 2026-12-31");
                }
            }
            case SINGLE_SELECT -> {
                String s = String.valueOf(v);
                if (!q.options().contains(s)) throw new IllegalArgumentException("Pick one of the options");
                yield s;
            }
            case MULTI_SELECT -> {
                List<String> picked = strings(v);
                if (!q.options().containsAll(picked)) throw new IllegalArgumentException("Pick from the options");
                yield picked;
            }
            case SKILLS -> {
                if (!(v instanceof List<?> list)) throw new IllegalArgumentException("Send a list of skills");
                List<Map<String, Object>> out = new ArrayList<>();
                for (Object item : list) {
                    String skill;
                    Double years = null;
                    if (item instanceof Map<?, ?> m) {
                        skill = String.valueOf(m.get("skill"));
                        if (m.get("years") != null) years = number(m.get("years"));
                    } else {
                        skill = String.valueOf(item);
                    }
                    if (!q.options().contains(skill)) throw new IllegalArgumentException("Unknown skill: " + skill);
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("skill", skill);
                    if (years != null) entry.put("years", years);
                    out.add(entry);
                }
                yield out;
            }
        };
    }

    /** Labels of the knockout questions this application fails. An unanswered knockout counts as failed. */
    static List<String> failedKnockouts(Form form, Map<String, Object> answers) {
        List<String> failed = new ArrayList<>();
        for (Question q : form.visible()) {
            if (q.knockout() != null && !passes(q, answers.get(q.key()))) failed.add(q.label());
        }
        return failed;
    }

    static boolean passes(Question q, Object answer) {
        if (blank(answer)) return false;
        String op = q.knockout().op().toUpperCase(Locale.ROOT);
        Object want = q.knockout().value();
        return switch (q.type()) {
            case YES_NO -> {
                boolean a = Boolean.TRUE.equals(answer) || "yes".equalsIgnoreCase(String.valueOf(answer)) || "true".equalsIgnoreCase(String.valueOf(answer));
                boolean w = Boolean.TRUE.equals(want) || "yes".equalsIgnoreCase(String.valueOf(want)) || "true".equalsIgnoreCase(String.valueOf(want));
                yield op.equals("EQ") == (a == w);
            }
            case NUMBER -> {
                double a = number(answer), w = number(want);
                yield switch (op) {
                    case "GTE" -> a >= w;
                    case "LTE" -> a <= w;
                    case "NEQ" -> a != w;
                    default -> a == w;
                };
            }
            case SINGLE_SELECT -> switch (op) {
                case "IN" -> strings(want).contains(String.valueOf(answer));
                case "NEQ" -> !String.valueOf(want).equals(String.valueOf(answer));
                default -> String.valueOf(want).equals(String.valueOf(answer));
            };
            case MULTI_SELECT -> strings(answer).contains(String.valueOf(want));
            case SKILLS -> skillNames(answer).contains(String.valueOf(want));
            default -> true;
        };
    }

    /** Points earned and available across scored questions: [earned, available]. */
    static int[] screeningPoints(Form form, Map<String, Object> answers) {
        int earned = 0, available = 0;
        for (Question q : form.visible()) {
            Scoring s = q.scoring();
            if (s == null) continue;
            Object a = answers.get(q.key());
            if (q.type() == Type.NUMBER && s.ranges() != null && !s.ranges().isEmpty()) {
                available += s.ranges().stream().mapToInt(Range::points).max().orElse(0);
                if (!blank(a)) {
                    double v = number(a);
                    earned += s.ranges().stream().filter(r -> v >= r.min()).mapToInt(Range::points).max().orElse(0);
                }
            } else if (s.options() != null && !s.options().isEmpty()) {
                if (q.type() == Type.MULTI_SELECT) {
                    available += s.options().values().stream().mapToInt(p -> Math.max(0, p)).sum();
                    if (!blank(a)) earned += strings(a).stream().mapToInt(o -> s.options().getOrDefault(o, 0)).sum();
                } else {
                    available += s.options().values().stream().mapToInt(Integer::intValue).max().orElse(0);
                    if (!blank(a)) {
                        String key = q.type() == Type.YES_NO ? (Boolean.TRUE.equals(a) ? "Yes" : "No") : String.valueOf(a);
                        earned += s.options().getOrDefault(key, 0);
                    }
                }
            }
        }
        return new int[]{Math.max(0, earned), Math.max(0, available)};
    }

    static List<String> skillNames(Object skillsAnswer) {
        if (!(skillsAnswer instanceof List<?> list)) return List.of();
        List<String> out = new ArrayList<>();
        for (Object item : list) {
            out.add(item instanceof Map<?, ?> m ? String.valueOf(m.get("skill")) : String.valueOf(item));
        }
        return out;
    }

    private static boolean blank(Object v) {
        return v == null || (v instanceof String s && s.isBlank()) || (v instanceof List<?> l && l.isEmpty());
    }

    private static String text(Object v, int max) {
        String s = String.valueOf(v).trim();
        if (s.length() > max) throw new IllegalArgumentException("At most " + max + " characters");
        return s;
    }

    static double number(Object v) {
        if (v instanceof Number n) return n.doubleValue();
        try {
            return Double.parseDouble(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Enter a number");
        }
    }

    private static List<String> strings(Object v) {
        if (v instanceof List<?> l) return l.stream().map(String::valueOf).toList();
        return List.of(String.valueOf(v));
    }

    private static ApiException invalid(String message) {
        return ApiException.unprocessable("FORM_INVALID", message);
    }
}
