package com.ndai.staff.review;

import com.ndai.staff.common.Periods;
import com.ndai.staff.review.ReviewImportService.Preview;
import com.ndai.staff.review.ReviewImportService.RowFix;
import com.ndai.staff.review.ReviewRules.Result;
import com.ndai.staff.review.ReviewService.ActionPatch;
import com.ndai.staff.review.ReviewService.ActionResponse;
import com.ndai.staff.review.ReviewService.CommentInput;
import com.ndai.staff.review.ReviewService.CycleInput;
import com.ndai.staff.review.ReviewService.CycleResponse;
import com.ndai.staff.review.ReviewService.Gate;
import com.ndai.staff.review.ReviewService.OverrideInput;
import com.ndai.staff.review.ReviewService.ReviewPatch;
import com.ndai.staff.review.ReviewService.ReviewResponse;
import com.ndai.staff.review.ReviewService.SelfAssessmentInput;
import com.ndai.staff.review.ReviewService.SignInput;
import com.ndai.staff.review.ReviewService.TemplateInput;
import com.ndai.staff.review.ReviewService.TemplateResponse;
import com.ndai.staff.review.ReviewService.TestInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

@Tag(name = "reviews")
@RestController
@RequestMapping("/api/v1")
class ReviewController {

    private static final String HR = "hasAnyRole('ORG_ADMIN','HR')";

    private final ReviewService service;
    private final ReviewImportService imports;

    ReviewController(ReviewService service, ReviewImportService imports) {
        this.service = service;
        this.imports = imports;
    }

    // ---------- Templates ----------
    @GetMapping("/review-templates")
    @PreAuthorize(HR)
    List<TemplateResponse> templates() {
        return service.listTemplates();
    }

    @GetMapping("/review-templates/{id}")
    @PreAuthorize(HR)
    TemplateResponse template(@PathVariable UUID id) {
        return service.getTemplate(id);
    }

    @Operation(summary = "Create a template. Weights (percent) must total 100; bands start at 0 and increase",
            description = "definition: { attendanceSource, attendanceBands {pct:[{min,score}], noNotice:[{max,score}]}, "
                    + "criteria:[{key,label,weight,type MANUAL|AUTO_ATTENDANCE,guidance}], bands:[{min,rating,outcome,actions}], "
                    + "flags:[{field,op,value,label,action}], excel {sheet, columns} }. GET a seeded template to see a full example.")
    @PostMapping("/review-templates")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(HR)
    TemplateResponse createTemplate(@Valid @RequestBody TemplateInput request) {
        return service.createTemplate(request);
    }

    @Operation(summary = "Save a template. If a cycle already used it, a new version is created instead")
    @PutMapping("/review-templates/{id}")
    @PreAuthorize(HR)
    TemplateResponse updateTemplate(@PathVariable UUID id, @Valid @RequestBody TemplateInput request) {
        return service.updateTemplate(id, request);
    }

    @Operation(summary = "Try the template with sample attendance and scores")
    @PostMapping("/review-templates/{id}/test")
    @PreAuthorize(HR)
    Result test(@PathVariable UUID id, @Valid @RequestBody TestInput request) {
        return service.testTemplate(id, request);
    }

    // ---------- Cycles ----------
    @GetMapping("/review-cycles")
    List<CycleResponse> cycles() {
        return service.listCycles();
    }

    @GetMapping("/review-cycles/{id}")
    CycleResponse cycle(@PathVariable UUID id) {
        return service.getCycle(id);
    }

    @PostMapping("/review-cycles")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(HR)
    CycleResponse createCycle(@Valid @RequestBody CycleInput request) {
        return service.createCycle(request);
    }

    @PatchMapping("/review-cycles/{id}")
    @PreAuthorize(HR)
    CycleResponse patchCycle(@PathVariable UUID id, @Valid @RequestBody CycleInput request) {
        return service.patchCycle(id, request);
    }

    @Operation(summary = "Open a cycle: one draft review per eligible person, attendance pre-filled, tasks for reviewers")
    @PostMapping("/review-cycles/{id}/open")
    @PreAuthorize(HR)
    CycleResponse open(@PathVariable UUID id) {
        return service.openCycle(id);
    }

    @PostMapping("/review-cycles/{id}/close")
    @PreAuthorize(HR)
    CycleResponse closeCycle(@PathVariable UUID id) {
        return service.closeCycle(id);
    }

    @Operation(summary = "Reviews in a cycle that I can see")
    @GetMapping("/review-cycles/{id}/reviews")
    List<ReviewResponse> cycleReviews(@PathVariable UUID id) {
        return service.cycleReviews(id);
    }

    @Operation(summary = "Download the scoresheet to fill in: names, attendance, 1-5 validation and live formulas")
    @GetMapping("/review-cycles/{id}/template.xlsx")
    ResponseEntity<byte[]> templateXlsx(@PathVariable UUID id) {
        return imports.templateXlsx(id);
    }

    @Operation(summary = "Upload a filled scoresheet (.xlsx, max 5 MB). Returns a preview; nothing changes until commit")
    @PostMapping(value = "/review-cycles/{id}/imports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    Preview upload(@PathVariable UUID id, @RequestPart("file") MultipartFile file) throws IOException {
        return imports.upload(id, file.getBytes(), file.getOriginalFilename());
    }

    @GetMapping("/review-imports/{id}")
    Preview importPreview(@PathVariable UUID id) {
        return imports.get(id);
    }

    @Operation(summary = "Pick or confirm the employee for a row (fuzzy and duplicate names always need this)")
    @PatchMapping("/review-imports/{id}/rows/{row}")
    Preview fixRow(@PathVariable UUID id, @PathVariable int row, @RequestBody RowFix request) {
        return imports.fixRow(id, row, request);
    }

    @Operation(summary = "Commit: updates draft reviews only; signed-by-both rows become SIGNED (offline)")
    @PostMapping("/review-imports/{id}/commit")
    Preview commit(@PathVariable UUID id) {
        return imports.commit(id);
    }

    // ---------- Reviews ----------
    @Operation(summary = "One review. Before it is shared, the employee sees only status and their self-assessment")
    @GetMapping("/reviews/{id}")
    ReviewResponse get(@PathVariable UUID id) {
        return service.get(id);
    }

    @Operation(summary = "Score a draft (reviewer, HR): scores {key: 1-5}, comments, follow-up date, agreed actions")
    @PatchMapping("/reviews/{id}")
    ReviewResponse patch(@PathVariable UUID id, @Valid @RequestBody ReviewPatch request) {
        return service.patch(id, request);
    }

    @PutMapping("/reviews/{id}/self-assessment")
    ReviewResponse selfAssessment(@PathVariable UUID id, @Valid @RequestBody SelfAssessmentInput request) {
        return service.selfAssessment(id, request);
    }

    @Operation(summary = "Override attendance numbers (system_with_override needs a reason of 5+ characters)")
    @PostMapping("/reviews/{id}/override-attendance")
    ReviewResponse overrideAttendance(@PathVariable UUID id, @Valid @RequestBody OverrideInput request) {
        return service.overrideAttendance(id, request);
    }

    @PostMapping("/reviews/{id}/submit")
    ReviewResponse submit(@PathVariable UUID id) {
        return service.submit(id);
    }

    @PostMapping("/reviews/{id}/calibrate")
    @PreAuthorize(HR)
    ReviewResponse calibrate(@PathVariable UUID id, @RequestBody(required = false) CommentInput request) {
        return service.calibrate(id, request == null ? null : request.comment());
    }

    @PostMapping("/reviews/{id}/share")
    ReviewResponse share(@PathVariable UUID id) {
        return service.share(id);
    }

    @PostMapping("/reviews/{id}/acknowledge")
    ReviewResponse acknowledge(@PathVariable UUID id) {
        return service.acknowledge(id);
    }

    @Operation(summary = "Dispute my review (10+ characters). HR upholds or reopens")
    @PostMapping("/reviews/{id}/dispute")
    ReviewResponse dispute(@PathVariable UUID id, @Valid @RequestBody CommentInput request) {
        return service.dispute(id, request.comment());
    }

    @PostMapping("/reviews/{id}/uphold")
    @PreAuthorize(HR)
    ReviewResponse uphold(@PathVariable UUID id) {
        return service.uphold(id);
    }

    @Operation(summary = "Back to draft (HR). Voids any signatures")
    @PostMapping("/reviews/{id}/reopen")
    @PreAuthorize(HR)
    ReviewResponse reopen(@PathVariable UUID id) {
        return service.reopen(id);
    }

    @Operation(summary = "Sign: type your full name and consent. Reviewer and employee both sign")
    @PostMapping("/reviews/{id}/sign")
    ReviewResponse sign(@PathVariable UUID id, @Valid @RequestBody SignInput request, HttpServletRequest http) {
        return service.sign(id, request, http.getRemoteAddr(), http.getHeader(HttpHeaders.USER_AGENT));
    }

    @Operation(summary = "Close a signed review (HR): band and flag actions, PDF to documents, follow-up task")
    @PostMapping("/reviews/{id}/close")
    @PreAuthorize(HR)
    ReviewResponse close(@PathVariable UUID id) {
        return service.close(id);
    }

    @Operation(summary = "Tick an agreed action. Doesn't void signatures")
    @PatchMapping("/reviews/{id}/actions/{actionId}")
    ActionResponse patchAction(@PathVariable UUID id, @PathVariable UUID actionId, @Valid @RequestBody ActionPatch request) {
        return service.patchAction(id, actionId, request.done());
    }

    @GetMapping("/reviews/{id}/pdf")
    ResponseEntity<byte[]> pdf(@PathVariable UUID id) {
        return service.pdf(id);
    }

    // ---------- Payroll gate ----------
    @Operation(summary = "Who can be paid: signed/closed review and closed attendance month. Finance sees no scores")
    @GetMapping("/review-cycles/{id}/payroll-gate")
    @PreAuthorize("hasAnyRole('ORG_ADMIN','HR','FINANCE')")
    Gate gateForCycle(@PathVariable UUID id) {
        return service.payrollGateForCycle(id);
    }

    @GetMapping("/payroll-gate")
    @PreAuthorize("hasAnyRole('ORG_ADMIN','HR','FINANCE')")
    Gate gate(@RequestParam String period) {
        return service.payrollGate(Periods.parse(period));
    }
}
