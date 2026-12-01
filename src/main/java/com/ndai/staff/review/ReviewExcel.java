package com.ndai.staff.review;

import com.ndai.staff.common.ApiException;
import com.ndai.staff.review.ReviewRules.Criterion;
import com.ndai.staff.review.ReviewRules.Definition;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataValidation;
import org.apache.poi.ss.usermodel.DataValidationConstraint;
import org.apache.poi.ss.usermodel.DataValidationHelper;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddressList;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.HttpStatus;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Reads and writes review scoresheets (spec 7.5). Pure apart from Apache POI; tested in ReviewExcelTest. */
final class ReviewExcel {

    static final long MAX_BYTES = 5L * 1024 * 1024;
    static final int MAX_ROWS = 2000;
    static final int MAX_COLUMNS = 100;

    private ReviewExcel() {
    }

    /** A raw value from a cell: text, number, boolean or date. Formulas give their cached result. */
    record CellValue(String text, BigDecimal number, Boolean bool, LocalDate date, boolean formula) {
        boolean blank() {
            return text == null && number == null && bool == null && date == null;
        }
    }

    /** One data row: field -> value. Field is "employee", "employee_number", an input field, or a criterion key. */
    record ParsedRow(int rowNumber, Map<String, CellValue> values) {
    }

    record Parsed(String sheet, List<ParsedRow> rows, List<String> missingColumns) {
    }

    /** Default header aliases. A template's excel.columns adds to them. */
    static Map<String, List<String>> aliases(Definition d) {
        Map<String, List<String>> a = new LinkedHashMap<>();
        a.put("employee", List.of("developer", "employee", "name", "staff", "employee name", "full name"));
        a.put("employee_number", List.of("employee number", "employee no", "emp no", "staff number", "staff no", "number"));
        a.put("expected_days", List.of("expected days", "expected"));
        a.put("days_present", List.of("days present", "present"));
        a.put("absent_with_notice", List.of("absent with notice"));
        a.put("absent_no_notice", List.of("absent no notice", "absent without notice"));
        a.put("final_score", List.of("final score"));
        a.put("manager_comments", List.of("comments", "manager comments"));
        a.put("agreed_actions", List.of("agreed actions", "actions"));
        a.put("follow_up_date", List.of("follow-up date", "follow up date", "followup date"));
        a.put("offline_signed", List.of("signed by both", "signed"));
        for (Criterion c : d.criteria()) {
            if (c.auto()) continue;
            a.put(c.key(), List.of(normalize(c.label()), normalize(c.key().replace('_', ' '))));
        }
        if (d.excel() != null && d.excel().columns() != null) {
            d.excel().columns().forEach((field, extra) -> {
                List<String> merged = new ArrayList<>(a.getOrDefault(field, List.of()));
                extra.forEach(x -> merged.add(normalize(x)));
                a.put(field, merged);
            });
        }
        return a;
    }

    /** Lowercase, trim, collapse spaces, drop bracketed hints like "(1-5)" or "(/100)" (step 3). */
    static String normalize(String header) {
        if (header == null) return "";
        return header.replaceAll("\\([^)]*\\)", " ").toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
    }

    /**
     * RV-21..RV-24: .xlsx only, no macros, no encryption, size and shape limits; the sheet is the mapped one or the
     * first where 60% of mapped headers match; header row within the first 10; columns matched by header, never by letter.
     */
    static Parsed parse(byte[] bytes, Definition d) {
        if (bytes.length > MAX_BYTES) throw new ApiException(HttpStatus.CONTENT_TOO_LARGE, "FILE_TOO_LARGE", "Scoresheets can be at most 5 MB");
        if (bytes.length >= 8 && (bytes[0] & 0xFF) == 0xD0 && (bytes[1] & 0xFF) == 0xCF) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BAD_FILE", "This file is password-protected or an old .xls. Save it as an unprotected .xlsx");
        }
        if (bytes.length < 4 || bytes[0] != 'P' || bytes[1] != 'K') {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BAD_FILE", "This isn't an Excel workbook (.xlsx)");
        }
        // RV-22: zip-bomb guards.
        ZipSecureFile.setMinInflateRatio(0.01);
        ZipSecureFile.setMaxEntrySize(50L * 1024 * 1024);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            if (wb.isMacroEnabled()) throw new ApiException(HttpStatus.BAD_REQUEST, "UNSUPPORTED_FILE_TYPE", "Macro-enabled workbooks (.xlsm) aren't accepted");
            Map<String, List<String>> aliases = aliases(d);
            List<String> required = new ArrayList<>(List.of("employee"));
            d.criteria().stream().filter(c -> !c.auto()).forEach(c -> required.add(c.key()));
            Sheet chosen = null;
            Map<String, Integer> columns = null;
            int headerRow = -1;
            String wanted = d.excel() == null ? null : d.excel().sheet();
            List<Sheet> order = new ArrayList<>();
            if (wanted != null && wb.getSheet(wanted) != null) order.add(wb.getSheet(wanted));
            for (int i = 0; i < wb.getNumberOfSheets(); i++) if (!order.contains(wb.getSheetAt(i))) order.add(wb.getSheetAt(i));
            for (Sheet s : order) {
                for (int r = 0; r < 10; r++) {
                    Row row = s.getRow(r);
                    if (row == null) continue;
                    Map<String, Integer> found = matchHeaders(row, aliases);
                    long hits = required.stream().filter(found::containsKey).count();
                    if (found.containsKey("employee") && hits >= Math.ceil(required.size() * 0.6)) {
                        chosen = s;
                        columns = found;
                        headerRow = r;
                        break;
                    }
                }
                if (chosen != null) break;
            }
            if (chosen == null) {
                throw ApiException.unprocessable("BAD_FILE", "No sheet has the expected column headers (at least 60% of them in the first 10 rows)");
            }
            if (chosen.getLastRowNum() - headerRow > MAX_ROWS) throw ApiException.unprocessable("BAD_FILE", "At most " + MAX_ROWS + " rows");
            Map<String, Integer> cols = columns;
            List<String> missing = required.stream().filter(k -> !cols.containsKey(k)).toList();
            List<ParsedRow> rows = new ArrayList<>();
            for (int r = headerRow + 1; r <= chosen.getLastRowNum(); r++) {
                Row row = chosen.getRow(r);
                if (row == null) continue;
                if (row.getLastCellNum() > MAX_COLUMNS) throw ApiException.unprocessable("BAD_FILE", "At most " + MAX_COLUMNS + " columns");
                Map<String, CellValue> values = new LinkedHashMap<>();
                for (var e : columns.entrySet()) values.put(e.getKey(), read(row.getCell(e.getValue())));
                CellValue name = values.get("employee");
                if (name == null || name.blank() || (name.text() != null && name.text().isBlank())) continue; // RV-24: skipped silently
                rows.add(new ParsedRow(r + 1, values));
            }
            return new Parsed(chosen.getSheetName(), rows, missing);
        } catch (EncryptedDocumentException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BAD_FILE", "This file is password-protected. Remove the password and upload again");
        } catch (IOException | RuntimeException e) {
            if (e instanceof ApiException api) throw api;
            throw new ApiException(HttpStatus.BAD_REQUEST, "BAD_FILE", "The workbook can't be read");
        }
    }

    private static Map<String, Integer> matchHeaders(Row row, Map<String, List<String>> aliases) {
        Map<String, Integer> found = new HashMap<>();
        for (Cell c : row) {
            if (c.getCellType() != CellType.STRING) continue;
            String h = normalize(c.getStringCellValue());
            if (h.isEmpty()) continue;
            for (var a : aliases.entrySet()) {
                if (!found.containsKey(a.getKey()) && a.getValue().contains(h)) {
                    found.put(a.getKey(), c.getColumnIndex());
                    break;
                }
            }
        }
        return found;
    }

    /** Step 4: raw values; for formula cells the cached result, flagged as a formula. */
    static CellValue read(Cell cell) {
        if (cell == null) return new CellValue(null, null, null, null, false);
        boolean formula = cell.getCellType() == CellType.FORMULA;
        CellType type = formula ? cell.getCachedFormulaResultType() : cell.getCellType();
        return switch (type) {
            case STRING -> {
                String s = cell.getStringCellValue();
                yield new CellValue(s == null || s.isBlank() ? null : s.trim(), null, null, null, formula);
            }
            case NUMERIC -> DateUtil.isCellDateFormatted(cell)
                    ? new CellValue(null, BigDecimal.valueOf(cell.getNumericCellValue()), null,
                    cell.getLocalDateTimeCellValue().toLocalDate(), formula)
                    : new CellValue(null, new BigDecimal(Double.toString(cell.getNumericCellValue())).stripTrailingZeros(), null, null, formula);
            case BOOLEAN -> new CellValue(null, null, cell.getBooleanCellValue(), null, formula);
            default -> new CellValue(null, null, null, null, formula);
        };
    }

    /** RV-27: a date cell, an Excel serial or ISO text. Other text is ambiguous (4/1/2027) and an error. */
    static LocalDate date(CellValue v) {
        if (v == null || v.blank()) return null;
        if (v.date() != null) return v.date();
        if (v.number() != null) return DateUtil.getLocalDateTime(v.number().doubleValue()).toLocalDate();
        try {
            return LocalDate.parse(v.text());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Use a date cell or YYYY-MM-DD, not '" + v.text() + "'");
        }
    }

    /** TRUE/FALSE, Yes/No, 1/0. */
    static Boolean bool(CellValue v) {
        if (v == null || v.blank()) return null;
        if (v.bool() != null) return v.bool();
        if (v.number() != null) return v.number().signum() != 0;
        String t = v.text().trim().toLowerCase(Locale.ROOT);
        if (List.of("true", "yes", "y", "1").contains(t)) return true;
        if (List.of("false", "no", "n", "0").contains(t)) return false;
        throw new IllegalArgumentException("Signed by both must be TRUE/FALSE, Yes/No or 1/0");
    }

    static String text(CellValue v) {
        if (v == null || v.blank()) return null;
        if (v.text() != null) return v.text();
        if (v.number() != null) return v.number().toPlainString();
        if (v.bool() != null) return v.bool().toString();
        return v.date().toString();
    }

    /** RV-25: token-sort similarity, 0..1. */
    static double similarity(String a, String b) {
        String x = tokens(a), y = tokens(b);
        if (x.isEmpty() || y.isEmpty()) return 0;
        int max = Math.max(x.length(), y.length());
        return 1.0 - (double) levenshtein(x, y) / max;
    }

    private static String tokens(String s) {
        return Arrays.stream(s.toLowerCase(Locale.ROOT).split("\\s+")).filter(t -> !t.isEmpty()).sorted().reduce((p, q) -> p + " " + q).orElse("");
    }

    private static int levenshtein(String a, String b) {
        int[] prev = new int[b.length() + 1], cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        return prev[b.length()];
    }

    // ---------- Template download ----------

    record TemplateRow(String employeeNumber, String name, BigDecimal expected, BigDecimal present, Integer withNotice,
                       Integer noNotice) {
    }

    /**
     * RV-32: names, hidden numbers, attendance, 1-5 validation and live formulas built from the template's own
     * thresholds, so the sheet still works offline. RV-33: text cells are always written as text, never formulas.
     */
    static byte[] template(Definition d, List<TemplateRow> rows) {
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet s = wb.createSheet(d.excel() != null && d.excel().sheet() != null ? d.excel().sheet() : "Scores");
            List<String> headers = new ArrayList<>(List.of("Employee number", "Employee", "Expected days", "Days present",
                    "Absent with notice", "Absent no notice", "Attendance %", "Attendance score (auto)"));
            List<Criterion> manual = d.criteria().stream().filter(c -> !c.auto()).toList();
            manual.forEach(c -> headers.add(c.label() + " (1-5)"));
            headers.addAll(List.of("Final score (/100)", "Rating", "Comments", "Agreed actions", "Follow-up date", "Signed by both"));
            Row h = s.createRow(0);
            for (int i = 0; i < headers.size(); i++) h.createCell(i).setCellValue(headers.get(i));
            int firstScore = 8, finalCol = firstScore + manual.size();
            Criterion auto = d.criteria().stream().filter(Criterion::auto).findFirst().orElse(null);
            for (int i = 0; i < rows.size(); i++) {
                TemplateRow t = rows.get(i);
                int r = i + 1, excelRow = r + 1;
                Row row = s.createRow(r);
                row.createCell(0).setCellValue(t.employeeNumber());
                row.createCell(1).setCellValue(t.name());
                if (t.expected() != null) row.createCell(2).setCellValue(t.expected().doubleValue());
                if (t.present() != null) row.createCell(3).setCellValue(t.present().doubleValue());
                if (t.withNotice() != null) row.createCell(4).setCellValue(t.withNotice());
                if (t.noNotice() != null) row.createCell(5).setCellValue(t.noNotice());
                String exp = "C" + excelRow, pres = "D" + excelRow, nn = "F" + excelRow, pct = "G" + excelRow, att = "H" + excelRow;
                row.createCell(6).setCellFormula("IF(" + exp + ">0," + pres + "/" + exp + ",\"\")");
                if (auto != null) row.createCell(7).setCellFormula("IF(" + exp + ">0,MIN(" + pctFormula(d, pct) + "," + noNoticeFormula(d, nn) + "),\"\")");
                StringBuilder sum = new StringBuilder();
                List<String> cells = new ArrayList<>();
                if (auto != null) {
                    sum.append(att).append("*").append(auto.weight().toPlainString());
                    cells.add(att);
                }
                for (int k = 0; k < manual.size(); k++) {
                    String ref = CellReference.convertNumToColString(firstScore + k) + excelRow;
                    if (!sum.isEmpty()) sum.append("+");
                    sum.append(ref).append("*").append(manual.get(k).weight().toPlainString());
                    cells.add(ref);
                }
                String finalRef = CellReference.convertNumToColString(finalCol) + excelRow;
                row.createCell(finalCol).setCellFormula("IF(COUNT(" + String.join(",", cells) + ")=" + cells.size()
                        + ",ROUND((" + sum + ")/5,0),\"\")");
                row.createCell(finalCol + 1).setCellFormula(ratingFormula(d, finalRef));
            }
            s.setColumnHidden(0, true);
            if (!rows.isEmpty() && !manual.isEmpty()) {
                DataValidationHelper helper = s.getDataValidationHelper();
                DataValidationConstraint c = helper.createIntegerConstraint(DataValidationConstraint.OperatorType.BETWEEN, "1", "5");
                DataValidation v = helper.createValidation(c, new CellRangeAddressList(1, rows.size(), firstScore, finalCol - 1));
                v.setShowErrorBox(true);
                s.addValidationData(v);
            }
            wb.setForceFormulaRecalculation(true);
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Could not build the workbook", e);
        }
    }

    private static String pctFormula(Definition d, String pct) {
        var bands = d.attendanceBands().pct().stream().sorted(Comparator.comparing(ReviewRules.PctBand::min).reversed()).toList();
        StringBuilder f = new StringBuilder();
        for (var b : bands) f.append("IF(").append(pct).append(">=").append(b.min().toPlainString()).append(",").append(b.score()).append(",");
        f.append("1").append(")".repeat(bands.size()));
        return f.toString();
    }

    private static String noNoticeFormula(Definition d, String nn) {
        var bands = d.attendanceBands().noNotice().stream().sorted(Comparator.comparingInt(ReviewRules.NoNoticeBand::max)).toList();
        StringBuilder f = new StringBuilder();
        for (var b : bands) f.append("IF(").append(nn).append("<=").append(b.max()).append(",").append(b.score()).append(",");
        f.append("1").append(")".repeat(bands.size()));
        return f.toString();
    }

    private static String ratingFormula(Definition d, String fin) {
        var bands = d.bands().stream().sorted(Comparator.comparingInt(ReviewRules.Band::min).reversed()).toList();
        StringBuilder f = new StringBuilder("IF(" + fin + "=\"\",\"\",");
        for (var b : bands) f.append("IF(").append(fin).append(">=").append(b.min()).append(",\"").append(b.rating().replace("\"", "")).append("\",");
        f.append("\"\"").append(")".repeat(bands.size())).append(")");
        return f.toString();
    }
}
