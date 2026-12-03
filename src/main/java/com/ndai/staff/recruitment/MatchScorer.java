package com.ndai.staff.recruitment;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The explainable match score (0-100, spec section 5). Rule-based so every point can be shown: it ranks and suggests,
 * a person decides. Never reads name, email, phone, age, gender or origin (they aren't inputs here). Pure.
 */
final class MatchScorer {

    /** Bump when the algorithm changes, so stored scores say how they were made. */
    static final String ALGORITHM = "v1";
    static final int MUST_HAVE_CAP = 59;

    private MatchScorer() {
    }

    record RequiredSkill(String skill, boolean mustHave) {
    }

    record LocationRule(List<String> basedIn, boolean allowRelocation) {
    }

    /** The job's structured requirements. Skills are canonical keys from the skills dictionary. */
    record Requirements(String minEducation, List<String> fieldsOfStudy, Double minYears, List<RequiredSkill> requiredSkills,
                        List<String> niceToHave, List<String> certifications, List<String> languages, LocationRule location) {

        static Requirements empty() {
            return new Requirements(null, List.of(), null, List.of(), List.of(), List.of(), List.of(), null);
        }

        List<String> allSkills() {
            List<String> all = new ArrayList<>();
            if (requiredSkills != null) requiredSkills.forEach(s -> all.add(s.skill()));
            if (niceToHave != null) niceToHave.stream().filter(s -> !all.contains(s)).forEach(all::add);
            return all;
        }
    }

    /** Points out of 100 per component; must total 100. */
    record Weights(int requiredSkills, int experience, int screening, int education, int niceToHave, int location) {
        static Weights defaults() {
            return new Weights(35, 20, 20, 10, 10, 5);
        }

        int total() {
            return requiredSkills + experience + screening + education + niceToHave + location;
        }
    }

    /** What the candidate gave us. cvText may be null (no CV text): then only the checklist counts as evidence. */
    record Inputs(Set<String> checklistSkills, String cvText, Double years, String educationLevel, String fieldOfStudy,
                  String location, Boolean willingToRelocate, int screeningEarned, int screeningAvailable,
                  String workplaceType, List<String> jobLocations) {
    }

    record SkillEvidence(String skill, boolean mustHave, boolean checklist, boolean cv, String cvLine, double score) {
    }

    record Component(String key, int weight, double score, double points, String explanation) {
    }

    record Result(int score, String bucket, boolean mustHaveMissing, List<Component> components, List<SkillEvidence> requiredSkills,
                  List<SkillEvidence> niceToHave, String version) {
    }

    static Result score(Requirements req, Weights w, Map<String, List<String>> synonyms, Inputs in, int requirementsVersion) {
        String cv = in.cvText() == null ? null : normalize(in.cvText());
        List<Component> parts = new ArrayList<>();

        List<SkillEvidence> required = new ArrayList<>();
        boolean mustHaveMissing = false;
        for (RequiredSkill rs : nullSafe(req.requiredSkills())) {
            SkillEvidence e = evidence(rs.skill(), rs.mustHave(), in.checklistSkills(), cv, synonyms);
            required.add(e);
            if (rs.mustHave() && e.score() == 0) mustHaveMissing = true;
        }
        double reqScore = required.isEmpty() ? 1 : required.stream().mapToDouble(SkillEvidence::score).average().orElse(1);
        parts.add(part("requiredSkills", w.requiredSkills(), reqScore, required.isEmpty() ? "No required skills set"
                : found(required) + " of " + required.size() + " required skills found"));

        double expScore;
        String expWhy;
        if (req.minYears() == null || req.minYears() <= 0) {
            expScore = 1;
            expWhy = "No minimum set";
        } else {
            double years = in.years() == null ? 0 : in.years();
            expScore = Math.min(1, years / req.minYears());
            expWhy = fmt(years) + " years stated / " + fmt(req.minYears()) + " required";
        }
        parts.add(part("experience", w.experience(), expScore, expWhy));

        double ansScore = in.screeningAvailable() == 0 ? 1 : (double) in.screeningEarned() / in.screeningAvailable();
        parts.add(part("screening", w.screening(), ansScore, in.screeningAvailable() == 0 ? "No scored questions"
                : in.screeningEarned() + " of " + in.screeningAvailable() + " points"));

        double eduScore;
        String eduWhy;
        int need = educationRank(req.minEducation());
        int have = educationRank(in.educationLevel());
        if (need < 0) {
            eduScore = 1;
            eduWhy = "No minimum set";
        } else {
            eduScore = have >= need ? 1 : have == need - 1 ? 0.5 : 0;
            eduWhy = (in.educationLevel() == null ? "Not stated" : in.educationLevel()) + " vs " + req.minEducation() + " required";
        }
        if (in.fieldOfStudy() != null && req.fieldsOfStudy() != null && req.fieldsOfStudy().stream()
                .anyMatch(f -> normalize(in.fieldOfStudy()).contains(normalize(f)))) {
            eduScore = Math.min(1, eduScore + 0.2);
            eduWhy += "; field of study matches";
        }
        parts.add(part("education", w.education(), eduScore, eduWhy));

        List<SkillEvidence> nice = new ArrayList<>();
        for (String s : nullSafe(req.niceToHave())) nice.add(evidence(s, false, in.checklistSkills(), cv, synonyms));
        double niceScore = nice.isEmpty() ? 1 : nice.stream().mapToDouble(SkillEvidence::score).average().orElse(1);
        parts.add(part("niceToHave", w.niceToHave(), niceScore, nice.isEmpty() ? "None listed"
                : found(nice) + " of " + nice.size() + " nice-to-have skills found"));

        double locScore;
        String locWhy;
        List<String> places = req.location() != null && req.location().basedIn() != null && !req.location().basedIn().isEmpty()
                ? req.location().basedIn() : nullSafe(in.jobLocations());
        if ("REMOTE".equalsIgnoreCase(in.workplaceType())) {
            locScore = 1;
            locWhy = "Remote job";
        } else if (places.isEmpty()) {
            locScore = 1;
            locWhy = "No location rule";
        } else if (in.location() != null && places.stream().anyMatch(p -> normalize(in.location()).contains(normalize(p)))) {
            locScore = 1;
            locWhy = "Based in " + in.location();
        } else if (Boolean.TRUE.equals(in.willingToRelocate()) && (req.location() == null || req.location().allowRelocation())) {
            locScore = 1;
            locWhy = "Willing to relocate";
        } else {
            locScore = 0;
            locWhy = "Not based in " + String.join(" / ", places);
        }
        parts.add(part("location", w.location(), locScore, locWhy));

        int total = (int) Math.round(parts.stream().mapToDouble(Component::points).sum());
        if (mustHaveMissing) total = Math.min(total, MUST_HAVE_CAP); // RULE: a missing must-have caps the score at 59
        return new Result(total, bucket(total), mustHaveMissing, parts, required, nice, ALGORITHM + "." + requirementsVersion);
    }

    static String bucket(int score) {
        return score >= 80 ? "STRONG" : score >= 60 ? "GOOD" : score >= 40 ? "POSSIBLE" : "LOW";
    }

    /** Checklist and CV = 1.0, one source only = 0.8, neither = 0. */
    private static SkillEvidence evidence(String skill, boolean mustHave, Set<String> checklist, String cv,
                                          Map<String, List<String>> synonyms) {
        boolean inList = checklist != null && checklist.contains(skill);
        String line = cv == null ? null : findLine(cv, synonyms.getOrDefault(skill, List.of(skill.replace('_', ' '))));
        boolean inCv = line != null;
        double s = inList && inCv ? 1 : inList || inCv ? 0.8 : 0;
        return new SkillEvidence(skill, mustHave, inList, inCv, line, s);
    }

    /** The CV line mentioning any synonym as a whole word or phrase, or null. */
    static String findLine(String normalizedCv, List<String> terms) {
        for (String term : terms) {
            String t = normalize(term).trim();
            if (t.isEmpty()) continue;
            Matcher m = Pattern.compile("(?<![a-z0-9+#])" + Pattern.quote(t) + "(?![a-z0-9+#])").matcher(normalizedCv);
            if (m.find()) {
                int start = normalizedCv.lastIndexOf('\n', m.start()) + 1;
                int end = normalizedCv.indexOf('\n', m.end());
                String line = normalizedCv.substring(start, end < 0 ? normalizedCv.length() : end).trim();
                return line.length() > 160 ? line.substring(0, 160) + "..." : line;
            }
        }
        return null;
    }

    /** Lowercase; punctuation becomes space except + # . (C++, C#, Node.js); newlines kept for evidence lines. */
    static String normalize(String text) {
        String lower = text.toLowerCase(Locale.ROOT).replace('\r', '\n');
        return lower.replaceAll("[^a-z0-9+#.\\n]+", " ").replaceAll(" *\\n[ \\n]*", "\n");
    }

    /** KCSE < Certificate < Diploma < Bachelor's < Master's < PhD; -1 when unknown. */
    static int educationRank(String level) {
        if (level == null || level.isBlank()) return -1;
        String l = level.toLowerCase(Locale.ROOT);
        if (l.contains("phd") || l.contains("doctor")) return 5;
        if (l.contains("master")) return 4;
        if (l.contains("bachelor") || l.contains("degree") || l.contains("bsc") || l.contains("b.sc")) return 3;
        if (l.contains("diploma")) return 2;
        if (l.contains("certificate")) return 1;
        if (l.contains("kcse") || l.contains("secondary") || l.contains("high school")) return 0;
        return -1;
    }

    private static Component part(String key, int weight, double score, String why) {
        return new Component(key, weight, Math.round(score * 1000) / 1000.0, Math.round(weight * score * 100) / 100.0, why);
    }

    private static long found(List<SkillEvidence> list) {
        return list.stream().filter(e -> e.score() > 0).count();
    }

    private static String fmt(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
    }

    private static <T> List<T> nullSafe(List<T> list) {
        return list == null ? List.of() : list;
    }

    /** Seed dictionary for a new org: canonical key, label, synonyms. Recruiters extend it in settings. */
    static Map<String, List<String>> seedDictionary() {
        Map<String, List<String>> d = new LinkedHashMap<>();
        d.put("react", List.of("React", "ReactJS", "React.js"));
        d.put("react_native", List.of("React Native", "RN"));
        d.put("typescript", List.of("TypeScript", "TS"));
        d.put("javascript", List.of("JavaScript", "JS", "ES6"));
        d.put("node", List.of("Node.js", "NodeJS", "Node"));
        d.put("java", List.of("Java"));
        d.put("spring_boot", List.of("Spring Boot", "Spring"));
        d.put("python", List.of("Python"));
        d.put("django", List.of("Django"));
        d.put("php", List.of("PHP"));
        d.put("laravel", List.of("Laravel"));
        d.put("postgresql", List.of("PostgreSQL", "Postgres", "psql"));
        d.put("mysql", List.of("MySQL"));
        d.put("mongodb", List.of("MongoDB", "Mongo"));
        d.put("docker", List.of("Docker"));
        d.put("kubernetes", List.of("Kubernetes", "K8s"));
        d.put("aws", List.of("AWS", "Amazon Web Services"));
        d.put("git", List.of("Git", "GitHub", "GitLab"));
        d.put("flutter", List.of("Flutter"));
        d.put("kotlin", List.of("Kotlin"));
        d.put("swift", List.of("Swift"));
        d.put("figma", List.of("Figma"));
        d.put("excel", List.of("Excel", "Microsoft Excel"));
        d.put("sql", List.of("SQL"));
        d.put("accounting", List.of("Accounting", "Bookkeeping"));
        d.put("customer_service", List.of("Customer service", "Customer support", "Customer care"));
        d.put("sales", List.of("Sales", "Business development"));
        d.put("driving", List.of("Driving", "Driver", "Driving licence", "Driving license"));
        d.put("mpesa", List.of("M-Pesa", "MPesa", "Daraja"));
        return d;
    }
}
