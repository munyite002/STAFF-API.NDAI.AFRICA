package com.ndai.staff.review;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.ImportRecord;
import com.ndai.staff.common.Json;
import com.ndai.staff.employee.Employee;
import com.ndai.staff.files.FileService;
import com.ndai.staff.files.StoredFile;
import com.ndai.staff.review.ReviewExcel.CellValue;
import com.ndai.staff.review.ReviewExcel.Parsed;
import com.ndai.staff.review.ReviewExcel.ParsedRow;
import com.ndai.staff.review.ReviewRecords.Cycle;
import com.ndai.staff.review.ReviewRecords.Review;
import com.ndai.staff.review.ReviewRules.Criterion;
import com.ndai.staff.review.ReviewRules.Definition;
import com.ndai.staff.review.ReviewRules.Inputs;
import com.ndai.staff.review.ReviewRules.Result;
import com.ndai.staff.security.CurrentUser;
import com.ndai.staff.security.Role;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Scoresheet import with preview and commit, and the template download (spec 7.5, RV-21..RV-33). */
@Service
class ReviewImportService {

    record Suggestion(UUID employeeId, String name, double similarity) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record RowPreview(int row, String name, String employeeNumber, UUID employeeId, String employeeName, String match,
                      boolean confirmed, List<Suggestion> suggestions, Inputs fileInputs, Map<String, Integer> scores,
                      String comments, List<String> actions, LocalDate followUpDate, Boolean offlineSigned,
                      Integer cachedFinalScore, Result result, String status, List<String> errors, List<String> warnings) {

        RowPreview withMatch(UUID id, String employeeName, String match, boolean confirmed) {
            return new RowPreview(row, name, employeeNumber, id, employeeName, match, confirmed, suggestions, fileInputs,
                    scores, comments, actions, followUpDate, offlineSigned, cachedFinalScore, result, status, errors, warnings);
        }

        RowPreview withCheck(Result result, String status, List<String> errors, List<String> warnings) {
            return new RowPreview(row, name, employeeNumber, employeeId, employeeName, match, confirmed, suggestions, fileInputs,
                    scores, comments, actions, followUpDate, offlineSigned, cachedFinalScore, result, status, errors, warnings);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Preview(UUID importId, UUID cycleId, String sheet, String status, List<String> missingColumns,
                   List<String> templateDifferences, Map<String, Long> counts, List<RowPreview> rows,
                   Map<String, Object> commitLog, List<String> parseErrors) {
    }

    record RowFix(UUID employeeId) {
    }

    private static final Set<String> CHECK_ERRORS = Set.of("Attendance columns are required for this template",
            "Days present can't exceed expected days");

    private final ReviewService reviews;
    private final ImportRecord.Repo imports;
    private final FileService files;
    private final ReviewRecords.ReviewRepo reviewRepo;
    private final com.ndai.staff.employee.EmployeeRepository employeeRepo;
    private final com.ndai.staff.audit.AuditService audit;

    ReviewImportService(ReviewService reviews, ImportRecord.Repo imports, FileService files, ReviewRecords.ReviewRepo reviewRepo,
                        com.ndai.staff.employee.EmployeeRepository employeeRepo, com.ndai.staff.audit.AuditService audit) {
        this.reviewRepo = reviewRepo;
        this.employeeRepo = employeeRepo;
        this.audit = audit;
        this.reviews = reviews;
        this.imports = imports;
        this.files = files;
    }

    /** Upload: parse, match, validate and recompute every row; store the preview for 24 hours (RV-29). */
    @Transactional
    Preview upload(UUID cycleId, byte[] bytes, String filename) {
        CurrentUser u = CurrentUser.get();
        Cycle cycle = reviews.cycle(cycleId);
        if (!"OPEN".equals(cycle.status)) throw ApiException.conflict("INVALID_TRANSITION", "Open the cycle before importing");
        List<Review> cycleReviews = reviewRepo.findByCycleId(cycle.getId());
        if (!u.isHr() && cycleReviews.stream().noneMatch(r -> ReviewService.isReviewer(r, u))) throw ApiException.forbidden();
        Definition def = reviews.definition(reviews.template(cycle.templateId));
        Parsed parsed = ReviewExcel.parse(bytes, def);
        StoredFile stored = files.store(bytes, filename == null ? "scoresheet.xlsx" : filename, Set.of(FileService.XLSX)); // RV-31
        Map<UUID, Employee> people = employeeRepo.findByIdIn(cycleReviews.stream().map(r -> r.employeeId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(Employee::getId, Function.identity()));

        List<RowPreview> rows = new ArrayList<>();
        for (ParsedRow pr : parsed.rows()) rows.add(match(read(pr, def), people));
        rows = check(rows, cycle, cycleReviews, people, def, u);

        ImportRecord rec = new ImportRecord();
        rec.kind = "REVIEW";
        rec.fileId = stored.getId();
        rec.createdBy = u.userId();
        Preview p = new Preview(null, cycle.getId(), parsed.sheet(), "PREVIEW", parsed.missingColumns(), weightDifferences(bytes, def),
                counts(rows), rows, null, null);
        rec.payload = Json.write(p);
        imports.save(rec);
        audit.record("review_import.upload", "review_cycle", cycle.getId(), rows.size() + " rows");
        return withId(p, rec.getId());
    }

    @Transactional(readOnly = true)
    Preview get(UUID importId) {
        ImportRecord rec = record(importId);
        return withId(Json.read(rec.payload, Preview.class), rec.getId());
    }

    /** Pick or confirm the employee for a row (RV-25: fuzzy and duplicate names always need a person to choose). */
    @Transactional
    Preview fixRow(UUID importId, int rowNumber, RowFix fix) {
        ImportRecord rec = record(importId);
        Preview p = Json.read(rec.payload, Preview.class);
        requirePreview(rec);
        Cycle cycle = reviews.cycle(p.cycleId());
        List<Review> cycleReviews = reviewRepo.findByCycleId(cycle.getId());
        Map<UUID, Employee> people = employeeRepo.findByIdIn(cycleReviews.stream().map(r -> r.employeeId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(Employee::getId, Function.identity()));
        Employee chosen = fix.employeeId() == null ? null : people.get(fix.employeeId());
        if (fix.employeeId() != null && chosen == null) throw ApiException.notFound("Employee in this cycle");
        List<RowPreview> rows = new ArrayList<>();
        boolean found = false;
        for (RowPreview r : p.rows()) {
            if (r.row() == rowNumber) {
                found = true;
                rows.add(chosen == null ? r.withMatch(null, null, "NONE", false) : r.withMatch(chosen.getId(), chosen.displayName(), "MANUAL", true));
            } else {
                rows.add(r);
            }
        }
        if (!found) throw ApiException.notFound("Row " + rowNumber);
        Definition def = reviews.definition(reviews.template(cycle.templateId));
        rows = check(rows, cycle, cycleReviews, people, def, CurrentUser.get());
        Preview next = new Preview(null, p.cycleId(), p.sheet(), "PREVIEW", p.missingColumns(), p.templateDifferences(), counts(rows), rows, null, null);
        rec.payload = Json.write(next);
        return withId(next, rec.getId());
    }

    /**
     * RV-29/RV-30: re-checks every row against current data, then updates drafts only. Anything else is left alone
     * and reported. Signed-by-both with a complete score becomes SIGNED (offline), attested by the uploader.
     */
    @Transactional
    Preview commit(UUID importId) {
        CurrentUser u = CurrentUser.get();
        ImportRecord rec = record(importId);
        requirePreview(rec);
        Preview p = Json.read(rec.payload, Preview.class);
        Cycle cycle = reviews.cycle(p.cycleId());
        List<Review> cycleReviews = reviewRepo.findByCycleId(cycle.getId());
        Map<UUID, Employee> people = employeeRepo.findByIdIn(cycleReviews.stream().map(r -> r.employeeId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(Employee::getId, Function.identity()));
        Definition def = reviews.definition(reviews.template(cycle.templateId));
        List<RowPreview> rows = check(p.rows(), cycle, cycleReviews, people, def, u);
        Map<UUID, Review> byEmployee = cycleReviews.stream().collect(Collectors.toMap(r -> r.employeeId, r -> r));

        List<Map<String, Object>> updated = new ArrayList<>(), unchanged = new ArrayList<>(), skipped = new ArrayList<>();
        for (RowPreview r : rows) {
            if ("ERROR".equals(r.status())) {
                skipped.add(Map.of("row", r.row(), "errors", r.errors()));
                continue;
            }
            Review review = byEmployee.get(r.employeeId());
            String before = review.status + "/" + review.finalScore;
            boolean applied = reviews.applyImport(review, def, r.fileInputs(), r.scores(), r.comments(), r.actions(),
                    r.followUpDate(), Boolean.TRUE.equals(r.offlineSigned()));
            if (applied) {
                Map<String, Object> log = new LinkedHashMap<>();
                log.put("row", r.row());
                log.put("reviewId", review.getId());
                log.put("employee", r.employeeName());
                log.put("before", before);
                log.put("after", review.status + "/" + review.finalScore);
                updated.add(log);
            } else {
                unchanged.add(Map.of("row", r.row(), "reviewId", review.getId(), "reason", "Review is " + review.status + "; only drafts are updated"));
            }
        }
        reviewRepo.flush();
        Map<String, Object> log = new LinkedHashMap<>();
        log.put("committedBy", u.userId());
        log.put("committedAt", Instant.now());
        log.put("updated", updated);
        log.put("unchanged", unchanged);
        log.put("skipped", skipped);
        Preview done = new Preview(null, p.cycleId(), p.sheet(), "COMMITTED", p.missingColumns(), p.templateDifferences(),
                counts(rows), rows, log, null);
        rec.payload = Json.write(done);
        rec.status = "COMMITTED";
        rec.committedAt = Instant.now();
        audit.record("review_import.commit", "review_cycle", cycle.getId(),
                updated.size() + " updated, " + unchanged.size() + " unchanged, " + skipped.size() + " skipped");
        return withId(done, rec.getId());
    }

    /** The department's sheet to fill in, with live formulas from the template (RV-32). */
    @Transactional(readOnly = true)
    ResponseEntity<byte[]> templateXlsx(UUID cycleId) {
        CurrentUser u = CurrentUser.get();
        Cycle cycle = reviews.cycle(cycleId);
        List<Review> list = reviewRepo.findByCycleId(cycle.getId()).stream().filter(r -> ReviewService.canScore(r, u)).toList();
        if (list.isEmpty() && !u.isHr()) throw ApiException.notFound("Review cycle");
        Map<UUID, Employee> people = employeeRepo.findByIdIn(list.stream().map(r -> r.employeeId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(Employee::getId, Function.identity()));
        Definition def = reviews.definition(reviews.template(cycle.templateId));
        List<ReviewExcel.TemplateRow> rows = list.stream().map(r -> {
            Employee e = people.get(r.employeeId);
            Inputs in = reviews.inputs(r);
            return new ReviewExcel.TemplateRow(e.getEmployeeNumber(), e.fullName(), in.expectedDays(), in.presentDays(),
                    in.absentWithNotice(), in.absentNoNotice());
        }).sorted((a, b) -> a.name().compareToIgnoreCase(b.name())).toList();
        byte[] bytes = ReviewExcel.template(def, rows);
        String name = cycle.name.replaceAll("[^A-Za-z0-9 _-]", "").trim().replace(' ', '_') + ".xlsx";
        return ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename=\"" + name + "\"")
                .contentType(org.springframework.http.MediaType.parseMediaType(FileService.XLSX))
                .body(bytes);
    }

    // ---------- Internals ----------

    /** Reads one row's raw values; problems become row errors, never exceptions. */
    private static RowPreview read(ParsedRow pr, Definition def) {
        Map<String, CellValue> v = pr.values();
        List<String> errors = new ArrayList<>();
        String name = ReviewExcel.text(v.get("employee"));
        String number = ReviewExcel.text(v.get("employee_number"));
        BigDecimal expected = number(v.get("expected_days"), "Expected days", errors);
        BigDecimal present = number(v.get("days_present"), "Days present", errors);
        BigDecimal withNotice = number(v.get("absent_with_notice"), "Absent with notice", errors);
        BigDecimal noNotice = number(v.get("absent_no_notice"), "Absent no notice", errors);
        Inputs file = new Inputs(expected, present, whole(withNotice, "Absent with notice", errors), whole(noNotice, "Absent no notice", errors));
        Map<String, Integer> scores = new LinkedHashMap<>();
        for (Criterion c : def.criteria()) {
            if (c.auto()) continue;
            CellValue cv = v.get(c.key());
            if (cv == null || cv.blank()) continue;
            BigDecimal n = cv.number() != null ? cv.number() : parseNumber(cv.text());
            if (n == null || n.stripTrailingZeros().scale() > 0 || n.intValue() < 1 || n.intValue() > 5) {
                errors.add(c.label() + " must be a whole number from 1 to 5"); // RV-26
            } else {
                scores.put(c.key(), n.intValue());
            }
        }
        LocalDate followUp = null;
        try {
            followUp = ReviewExcel.date(v.get("follow_up_date"));
        } catch (IllegalArgumentException e) {
            errors.add("Follow-up date: " + e.getMessage());
        }
        Boolean signed = null;
        try {
            signed = ReviewExcel.bool(v.get("offline_signed"));
        } catch (IllegalArgumentException e) {
            errors.add(e.getMessage());
        }
        String actionsText = ReviewExcel.text(v.get("agreed_actions"));
        List<String> actions = actionsText == null ? null : Arrays.stream(actionsText.split("\\r?\\n"))
                .map(String::trim).map(s -> s.replaceFirst("^[-*\\u2022]\\s*", "")).filter(s -> !s.isEmpty()).toList();
        CellValue cached = v.get("final_score");
        Integer cachedFinal = cached == null || cached.number() == null ? null : cached.number().setScale(0, java.math.RoundingMode.HALF_UP).intValue();
        return new RowPreview(pr.rowNumber(), name, number, null, null, "NONE", false, null, file, scores,
                ReviewExcel.text(v.get("manager_comments")), actions, followUp, signed, cachedFinal, null, null, errors, List.of());
    }

    /** RV-25: number, then exact name in the cycle, then similarity of 0.9 or more (needs confirming). */
    private static RowPreview match(RowPreview r, Map<UUID, Employee> people) {
        if (r.employeeNumber() != null) {
            for (Employee e : people.values()) {
                if (e.getEmployeeNumber().equalsIgnoreCase(r.employeeNumber())) return r.withMatch(e.getId(), e.displayName(), "NUMBER", true);
            }
        }
        String n = r.name().trim().replaceAll("\\s+", " ");
        List<Employee> exact = people.values().stream().filter(e -> e.fullName().equalsIgnoreCase(n)
                || (e.getFirstName() + " " + e.getLastName()).equalsIgnoreCase(n) || e.displayName().equalsIgnoreCase(n)).toList();
        if (exact.size() == 1) return r.withMatch(exact.getFirst().getId(), exact.getFirst().displayName(), "EXACT", true);
        List<Suggestion> similar = people.values().stream()
                .map(e -> new Suggestion(e.getId(), e.fullName(), Math.max(ReviewExcel.similarity(n, e.fullName()),
                        ReviewExcel.similarity(n, e.getFirstName() + " " + e.getLastName()))))
                .filter(s -> s.similarity() >= 0.9 || exact.stream().anyMatch(e -> e.getId().equals(s.employeeId())))
                .sorted((a, b) -> Double.compare(b.similarity(), a.similarity())).toList();
        RowPreview withSuggestions = new RowPreview(r.row(), r.name(), r.employeeNumber(), null, null, exact.size() > 1 ? "AMBIGUOUS" : "NONE",
                false, similar, r.fileInputs(), r.scores(), r.comments(), r.actions(), r.followUpDate(), r.offlineSigned(),
                r.cachedFinalScore(), r.result(), r.status(), r.errors(), r.warnings());
        if (exact.size() <= 1 && similar.size() == 1) {
            Suggestion s = similar.getFirst();
            return withSuggestions.withMatch(s.employeeId(), people.get(s.employeeId()).displayName(), "FUZZY", false);
        }
        return withSuggestions;
    }

    /** RV-26: row checks. Errors block only their row; warnings don't block. */
    private List<RowPreview> check(List<RowPreview> rows, Cycle cycle, List<Review> cycleReviews, Map<UUID, Employee> people,
                                   Definition def, CurrentUser u) {
        Map<UUID, Review> byEmployee = cycleReviews.stream().collect(Collectors.toMap(r -> r.employeeId, r -> r));
        Map<UUID, Long> seen = rows.stream().filter(r -> r.employeeId() != null)
                .collect(Collectors.groupingBy(RowPreview::employeeId, Collectors.counting()));
        Set<UUID> reported = new HashSet<>();
        boolean upload = "UPLOAD".equals(def.attendanceSource());
        List<RowPreview> out = new ArrayList<>();
        for (RowPreview r : rows) {
            // Keep the errors from reading the cells; the checks below run again on every pass.
            List<String> errors = new ArrayList<>(r.errors() == null ? List.of() : r.errors().stream()
                    .filter(e -> !e.startsWith("Match:") && !CHECK_ERRORS.contains(e)).toList());
            List<String> warnings = new ArrayList<>();
            Review review = r.employeeId() == null ? null : byEmployee.get(r.employeeId());
            if (r.employeeId() == null) {
                errors.add("Match: pick the employee for '" + r.name() + "'" + ("AMBIGUOUS".equals(r.match()) ? " (several people have this name)" : ""));
            } else if (!r.confirmed()) {
                errors.add("Match: confirm that '" + r.name() + "' is " + r.employeeName());
            } else if (seen.getOrDefault(r.employeeId(), 0L) > 1 && !reported.add(r.employeeId())) {
                errors.add("Match: " + r.employeeName() + " appears more than once");
            } else if (review == null) {
                errors.add("Match: " + r.employeeName() + " isn't in this cycle");
            } else if (!ReviewService.canScore(review, u)) {
                errors.add("Match: you can't score " + r.employeeName()); // a manager's file holds only their people
            }
            Inputs f = r.fileInputs();
            if (upload && (f.expectedDays() == null || f.presentDays() == null || f.absentWithNotice() == null || f.absentNoNotice() == null)) {
                errors.add("Attendance columns are required for this template");
            }
            if (f.expectedDays() != null && f.presentDays() != null && f.presentDays().compareTo(f.expectedDays()) > 0) {
                errors.add("Days present can't exceed expected days");
            }
            if (f.expectedDays() != null && f.presentDays() != null && f.absentWithNotice() != null && f.absentNoNotice() != null
                    && f.presentDays().add(BigDecimal.valueOf(f.absentWithNotice() + f.absentNoNotice())).compareTo(f.expectedDays()) != 0) {
                warnings.add("Present + absences don't add up to expected days");
            }
            Inputs effective = upload || review == null ? f : reviews.inputs(review);
            if (!upload && review != null && f.expectedDays() != null && !sameAttendance(f, effective)) {
                warnings.add("The sheet's attendance differs from the system's; the system's numbers are used");
            }
            Result result = ReviewRules.compute(def, effective, r.scores());
            if (r.cachedFinalScore() != null && result.finalScore() != null && !r.cachedFinalScore().equals(result.finalScore())) {
                warnings.add("The sheet says " + r.cachedFinalScore() + " but the score works out to " + result.finalScore()); // RV-24
            }
            if (result.finalScore() == null) warnings.add("Not every criterion is scored yet");
            if (review != null && !"DRAFT".equals(review.status)) warnings.add("Review is " + review.status + " and won't be changed");
            String status = !errors.isEmpty() ? "ERROR" : !warnings.isEmpty() ? "WARNING" : "OK";
            out.add(new RowPreview(r.row(), r.name(), r.employeeNumber(), r.employeeId(), r.employeeName(), r.match(), r.confirmed(),
                    r.suggestions(), r.fileInputs(), r.scores(), r.comments(), r.actions(), r.followUpDate(), r.offlineSigned(),
                    r.cachedFinalScore(), result, status, errors, warnings));
        }
        return out;
    }

    /** RV-28: the "Weights & bands" sheet is compared only; the template wins. */
    private static List<String> weightDifferences(byte[] bytes, Definition def) {
        List<String> diffs = new ArrayList<>();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            Sheet s = null;
            for (int i = 0; i < wb.getNumberOfSheets(); i++) {
                if (ReviewExcel.normalize(wb.getSheetName(i)).contains("weight")) s = wb.getSheetAt(i);
            }
            if (s == null) return diffs;
            Map<String, Criterion> byLabel = def.criteria().stream().collect(Collectors.toMap(c -> ReviewExcel.normalize(c.label()), c -> c, (a, b) -> a));
            Map<String, ReviewRules.Band> byRating = def.bands().stream().collect(Collectors.toMap(b -> ReviewExcel.normalize(b.rating()), b -> b, (a, b) -> a));
            for (Row row : s) {
                String label = ReviewExcel.normalize(ReviewExcel.text(ReviewExcel.read(row.getCell(0))));
                BigDecimal value = null;
                for (int c = 1; c <= 3 && value == null; c++) value = ReviewExcel.read(row.getCell(c)).number();
                if (value == null) continue;
                Criterion cr = byLabel.get(label);
                if (cr != null) {
                    BigDecimal pct = value.compareTo(BigDecimal.ONE) <= 0 ? value.multiply(BigDecimal.valueOf(100)) : value;
                    if (pct.compareTo(cr.weight()) != 0) diffs.add(cr.label() + ": sheet " + pct.stripTrailingZeros().toPlainString() + "%, template " + cr.weight().stripTrailingZeros().toPlainString() + "%");
                }
                // Band rows usually hold the min score first and the rating next to it.
                String rating = ReviewExcel.normalize(ReviewExcel.text(ReviewExcel.read(row.getCell(1))));
                ReviewRules.Band b = byRating.get(rating);
                BigDecimal min = ReviewExcel.read(row.getCell(0)).number();
                if (b != null && min != null && min.intValue() != b.min()) diffs.add(b.rating() + ": sheet from " + min.intValue() + ", template from " + b.min());
            }
        } catch (Exception e) {
            // A sheet we can't compare isn't an error: the template wins anyway.
        }
        return diffs;
    }

    private static boolean sameAttendance(Inputs a, Inputs b) {
        return eq(a.expectedDays(), b.expectedDays()) && eq(a.presentDays(), b.presentDays())
                && java.util.Objects.equals(a.absentWithNotice(), b.absentWithNotice()) && java.util.Objects.equals(a.absentNoNotice(), b.absentNoNotice());
    }

    private static boolean eq(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    private static BigDecimal number(CellValue v, String label, List<String> errors) {
        if (v == null || v.blank()) return null;
        BigDecimal n = v.number() != null ? v.number() : parseNumber(v.text());
        if (n == null || n.signum() < 0) {
            errors.add(label + " must be a number of 0 or more");
            return null;
        }
        return n;
    }

    private static Integer whole(BigDecimal n, String label, List<String> errors) {
        if (n == null) return null;
        if (n.stripTrailingZeros().scale() > 0) {
            errors.add(label + " must be a whole number");
            return null;
        }
        return n.intValue();
    }

    private static BigDecimal parseNumber(String s) {
        try {
            return s == null ? null : new BigDecimal(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Map<String, Long> counts(List<RowPreview> rows) {
        Map<String, Long> c = new LinkedHashMap<>();
        c.put("ok", rows.stream().filter(r -> "OK".equals(r.status())).count());
        c.put("warning", rows.stream().filter(r -> "WARNING".equals(r.status())).count());
        c.put("error", rows.stream().filter(r -> "ERROR".equals(r.status())).count());
        return c;
    }

    private ImportRecord record(UUID id) {
        CurrentUser u = CurrentUser.get();
        ImportRecord rec = imports.findInOrg(id).filter(i -> "REVIEW".equals(i.kind)).orElseThrow(() -> ApiException.notFound("Import"));
        if (!u.isHr() && !java.util.Objects.equals(rec.createdBy, u.userId())) throw ApiException.notFound("Import"); // uploader, Admin, HR
        return rec;
    }

    private static void requirePreview(ImportRecord rec) {
        if ("COMMITTED".equals(rec.status)) throw ApiException.conflict("ALREADY_DECIDED", "This import is already committed");
        if (rec.expired()) throw ApiException.conflict("INVALID_TRANSITION", "This preview expired after 24 hours. Upload again");
    }

    private static Preview withId(Preview p, UUID id) {
        return new Preview(id, p.cycleId(), p.sheet(), p.status(), p.missingColumns(), p.templateDifferences(), p.counts(),
                p.rows(), p.commitLog(), p.parseErrors());
    }

    static boolean manager(CurrentUser u) {
        return u.has(Role.MANAGER);
    }
}
