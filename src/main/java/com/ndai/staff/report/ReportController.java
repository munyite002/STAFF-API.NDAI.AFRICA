package com.ndai.staff.report;

import com.ndai.staff.report.ReportService.Panel;
import com.ndai.staff.report.ReportService.Table;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

@Tag(name = "reports")
@RestController
@RequestMapping("/api/v1")
class ReportController {

    private final ReportService service;

    ReportController(ReportService service) {
        this.service = service;
    }

    @Operation(summary = "Everything the home page needs in one call; panels depend on my roles. Each is {data} or {error}")
    @GetMapping("/dashboard")
    Map<String, Panel> dashboard() {
        return service.dashboard();
    }

    @Operation(summary = "Charts data: attendance by department and month, scores, ratings, leave by type, policy reading",
            description = "Finance gets no score figures. Averages over fewer than 3 people are hidden except for HR and Admin.")
    @GetMapping("/analytics")
    Map<String, Object> analytics(@RequestParam(defaultValue = "3") int months, @RequestParam(required = false) UUID departmentId) {
        return service.analytics(Math.max(1, Math.min(months, 12)), departmentId);
    }

    @Operation(summary = "A report as JSON or CSV",
            description = "id: headcount, leave-liability, leave-taken, attendance, probation, contracts-expiring, review-completion, "
                    + "policy-acks. period=YYYY-MM (default last month), days (contracts-expiring), cycleId (review-completion). "
                    + "Finance can run leave-liability, leave-taken, attendance, contracts-expiring and review-completion (no scores).")
    @GetMapping("/reports/{id}")
    ResponseEntity<?> report(@PathVariable String id, @RequestParam(defaultValue = "json") String format,
                             @RequestParam(required = false) String period, @RequestParam(required = false) Integer days,
                             @RequestParam(required = false) UUID cycleId) {
        Table t = service.report(id, period, days, cycleId);
        if ("csv".equals(format)) {
            String filters = "period=" + period + " days=" + days + " cycle=" + cycleId;
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + id + ".csv\"")
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .contentType(new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8))
                    .body(service.csv(t, filters));
        }
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(t);
    }
}
