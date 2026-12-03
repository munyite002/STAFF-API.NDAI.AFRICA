package com.ndai.staff.recruitment;

import com.ndai.staff.recruitment.RecruitmentDtos.*;
import com.ndai.staff.recruitment.RecruitmentRecords.JobStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Staff side of careers (spec 6.3). Who may do what is checked in the services (spec 9.2). */
@Tag(name = "recruitment")
@RestController
@RequestMapping("/api/v1")
class RecruitmentController {

    private final JobService jobs;
    private final ApplicationService applications;
    private final HiringService hiring;

    RecruitmentController(JobService jobs, ApplicationService applications, HiringService hiring) {
        this.jobs = jobs;
        this.applications = applications;
        this.hiring = hiring;
    }

    // ---------- Settings, website integration, question bank, skills ----------

    @GetMapping("/recruitment/settings")
    SettingsResponse settings() {
        return jobs.settings();
    }

    @PatchMapping("/recruitment/settings")
    SettingsResponse updateSettings(@Valid @RequestBody SettingsRequest r) {
        return jobs.updateSettings(r);
    }

    @GetMapping("/recruitment/website-integration")
    IntegrationResponse integration() {
        return jobs.integration();
    }

    @PatchMapping("/recruitment/website-integration")
    @Operation(summary = "Website links, custom apply domain, webhook. rotateWebhookSecret=true shows a new secret once.")
    IntegrationResponse updateIntegration(@Valid @RequestBody IntegrationRequest r) {
        return jobs.updateIntegration(r);
    }

    @PostMapping("/recruitment/website-integration/test-webhook")
    TestWebhookResponse testWebhook() {
        return jobs.testWebhook();
    }

    @GetMapping("/recruitment/question-bank")
    List<BankQuestionResponse> bank() {
        return jobs.bank();
    }

    @PostMapping("/recruitment/question-bank")
    @ResponseStatus(HttpStatus.CREATED)
    BankQuestionResponse addBankQuestion(@Valid @RequestBody BankQuestionRequest r) {
        return jobs.saveBankQuestion(null, r);
    }

    @PutMapping("/recruitment/question-bank/{id}")
    BankQuestionResponse saveBankQuestion(@PathVariable UUID id, @Valid @RequestBody BankQuestionRequest r) {
        return jobs.saveBankQuestion(id, r);
    }

    @DeleteMapping("/recruitment/question-bank/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteBankQuestion(@PathVariable UUID id) {
        jobs.deleteBankQuestion(id);
    }

    @GetMapping("/recruitment/skills-dictionary")
    List<SkillResponse> skills() {
        return jobs.skills();
    }

    @PostMapping("/recruitment/skills-dictionary")
    @ResponseStatus(HttpStatus.CREATED)
    SkillResponse addSkill(@Valid @RequestBody SkillRequest r) {
        return jobs.saveSkill(null, r);
    }

    @PutMapping("/recruitment/skills-dictionary/{id}")
    SkillResponse saveSkill(@PathVariable UUID id, @Valid @RequestBody SkillRequest r) {
        return jobs.saveSkill(id, r);
    }

    @DeleteMapping("/recruitment/skills-dictionary/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteSkill(@PathVariable UUID id) {
        jobs.deleteSkill(id);
    }

    @GetMapping("/recruitment/home")
    HomeSummary home() {
        return jobs.home();
    }

    @GetMapping("/reports/recruitment")
    RecruitmentReport report(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return applications.report(from, to);
    }

    // ---------- Jobs ----------

    @GetMapping("/jobs")
    List<JobResponse> jobs(@RequestParam(required = false) JobStatus status, @RequestParam(required = false) UUID departmentId,
                           @RequestParam(required = false) UUID hiringManagerId) {
        return jobs.list(status, departmentId, hiringManagerId);
    }

    @PostMapping("/jobs")
    @ResponseStatus(HttpStatus.CREATED)
    JobResponse createJob(@Valid @RequestBody JobRequest r) {
        return jobs.create(r);
    }

    @GetMapping("/jobs/{id}")
    JobResponse job(@PathVariable UUID id) {
        return jobs.get(id);
    }

    @PatchMapping("/jobs/{id}")
    JobResponse updateJob(@PathVariable UUID id, @Valid @RequestBody JobRequest r) {
        return jobs.update(id, r);
    }

    @PostMapping("/jobs/{id}/submit-approval")
    JobResponse submitForApproval(@PathVariable UUID id) {
        return jobs.submitForApproval(id);
    }

    @PostMapping("/jobs/{id}/approve")
    JobResponse approve(@PathVariable UUID id) {
        return jobs.approve(id);
    }

    @PostMapping("/jobs/{id}/publish")
    JobResponse publish(@PathVariable UUID id) {
        return jobs.publish(id);
    }

    @PostMapping("/jobs/{id}/pause")
    JobResponse pause(@PathVariable UUID id) {
        return jobs.pause(id);
    }

    @PostMapping("/jobs/{id}/close")
    JobResponse close(@PathVariable UUID id) {
        return jobs.close(id);
    }

    @PostMapping("/jobs/{id}/reopen")
    JobResponse reopen(@PathVariable UUID id) {
        return jobs.reopen(id);
    }

    @PostMapping("/jobs/{id}/archive")
    JobResponse archive(@PathVariable UUID id) {
        return jobs.archive(id);
    }

    @PostMapping("/jobs/{id}/duplicate")
    @ResponseStatus(HttpStatus.CREATED)
    JobResponse duplicate(@PathVariable UUID id) {
        return jobs.duplicate(id);
    }

    @GetMapping("/jobs/{id}/form")
    FormResponse form(@PathVariable UUID id) {
        return jobs.form(id);
    }

    @PutMapping("/jobs/{id}/form")
    @Operation(summary = "Saves a new form version. Once applications exist, questions can only be added or hidden.")
    FormResponse saveForm(@PathVariable UUID id, @RequestBody FormRules.Form form) {
        return jobs.saveForm(id, form);
    }

    @GetMapping("/jobs/{id}/stages")
    List<StageDto> stages(@PathVariable UUID id) {
        return jobs.stages(id);
    }

    @PutMapping("/jobs/{id}/stages")
    List<StageDto> saveStages(@PathVariable UUID id, @RequestBody List<@Valid StageDto> stages) {
        return jobs.saveStages(id, stages);
    }

    @GetMapping("/jobs/{id}/team")
    List<TeamMemberDto> team(@PathVariable UUID id) {
        return jobs.team(id);
    }

    @PutMapping("/jobs/{id}/team")
    List<TeamMemberDto> saveTeam(@PathVariable UUID id, @RequestBody List<@Valid TeamMemberDto> members) {
        return jobs.saveTeam(id, members);
    }

    @PostMapping("/jobs/{id}/rescore")
    RescoreResponse rescore(@PathVariable UUID id) {
        return jobs.rescore(id);
    }

    @GetMapping("/jobs/{id}/stats")
    JobStats stats(@PathVariable UUID id) {
        return jobs.stats(id);
    }

    // ---------- Applications ----------

    @GetMapping("/jobs/{id}/applications")
    List<ApplicationRow> applicationsOf(@PathVariable UUID id, @RequestParam(required = false) UUID stageId,
                                        @RequestParam(required = false) String bucket, @RequestParam(required = false) String eligibility,
                                        @RequestParam(required = false) Integer minScore, @RequestParam(required = false) List<String> skills,
                                        @RequestParam(required = false) String source, @RequestParam(required = false) String tag,
                                        @RequestParam(required = false) String q, @RequestParam(defaultValue = "false") boolean suggested) {
        return applications.list(id, stageId, bucket, eligibility, minScore, skills, source, tag, q, suggested);
    }

    @GetMapping("/applications/{id}")
    ApplicationDetail application(@PathVariable UUID id) {
        return applications.get(id);
    }

    @GetMapping("/applications/{id}/cv")
    ResponseEntity<byte[]> cv(@PathVariable UUID id) {
        return applications.cv(id);
    }

    @GetMapping("/applications/{id}/files/{fileId}")
    ResponseEntity<byte[]> file(@PathVariable UUID id, @PathVariable UUID fileId) {
        return applications.file(id, fileId);
    }

    @PostMapping("/applications/{id}/move")
    ApplicationDetail move(@PathVariable UUID id, @Valid @RequestBody MoveRequest r) {
        return applications.move(id, r);
    }

    @PostMapping("/applications/bulk")
    BulkResponse bulk(@Valid @RequestBody BulkRequest r) {
        return applications.bulk(r);
    }

    @PostMapping("/applications/export")
    ResponseEntity<byte[]> export(@Valid @RequestBody ExportRequest r) {
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"applicants.csv\"")
                .contentType(MediaType.parseMediaType("text/csv; charset=utf-8")).body(applications.export(r.ids()));
    }

    @GetMapping("/applications/{id}/notes")
    List<NoteResponse> notes(@PathVariable UUID id) {
        return applications.notes(id);
    }

    @PostMapping("/applications/{id}/notes")
    @ResponseStatus(HttpStatus.CREATED)
    NoteResponse addNote(@PathVariable UUID id, @Valid @RequestBody NoteRequest r) {
        return applications.addNote(id, r);
    }

    @PatchMapping("/applications/{id}/notes/{noteId}")
    NoteResponse editNote(@PathVariable UUID id, @PathVariable UUID noteId, @Valid @RequestBody NoteRequest r) {
        return applications.editNote(id, noteId, r);
    }

    @DeleteMapping("/applications/{id}/notes/{noteId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteNote(@PathVariable UUID id, @PathVariable UUID noteId) {
        applications.deleteNote(id, noteId);
    }

    // ---------- Candidates and talent pool ----------

    @GetMapping("/candidates")
    List<CandidateRow> candidates(@RequestParam(required = false) String q) {
        return applications.candidates(q);
    }

    @GetMapping("/candidates/{id}")
    CandidateDetail candidate(@PathVariable UUID id) {
        return applications.candidate(id);
    }

    @PostMapping("/candidates/{id}/anonymize")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Removes the person's data (deletion requests). Keeps job, stages, source and score for reports.")
    void anonymize(@PathVariable UUID id) {
        applications.anonymize(id);
    }

    @GetMapping("/talent-pool")
    List<CandidateRow> talentPool(@RequestParam(required = false) String skill, @RequestParam(required = false) String location,
                                  @RequestParam(required = false) Double minYears, @RequestParam(required = false) String tag) {
        return applications.talentPool(skill, location, minYears, tag);
    }

    @PostMapping("/talent-pool/{candidateId}/invite")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void invite(@PathVariable UUID candidateId, @Valid @RequestBody PoolInviteRequest r) {
        applications.invite(candidateId, r);
    }

    // ---------- Staff: internal jobs and referrals ----------

    @GetMapping("/careers/internal-jobs")
    List<InternalJob> internalJobs() {
        return applications.internalJobs();
    }

    @PostMapping("/careers/internal-jobs/{jobId}/apply")
    @ResponseStatus(HttpStatus.CREATED)
    UUID applyInternally(@PathVariable UUID jobId, @Valid @RequestBody InternalApplyRequest r) {
        return applications.applyInternally(jobId, r);
    }

    @GetMapping("/careers/referral-link")
    ReferralLink referralLink() {
        return applications.referralLink();
    }

    @GetMapping("/careers/my-referrals")
    List<MyReferral> myReferrals() {
        return applications.myReferrals();
    }

    // ---------- Interviews and scorecards ----------

    @GetMapping("/interviews")
    List<InterviewResponse> interviews(@RequestParam(required = false) UUID applicationId,
                                       @RequestParam(required = false) Instant from, @RequestParam(required = false) Instant to) {
        return hiring.list(applicationId, from, to);
    }

    @PostMapping("/interviews")
    @ResponseStatus(HttpStatus.CREATED)
    InterviewResponse schedule(@Valid @RequestBody InterviewRequest r) {
        return hiring.schedule(r);
    }

    @GetMapping("/interviews/{id}")
    InterviewResponse interview(@PathVariable UUID id) {
        return hiring.get(id);
    }

    @PatchMapping("/interviews/{id}")
    @Operation(summary = "Change, cancel (status=CANCELLED) or complete an interview")
    InterviewResponse updateInterview(@PathVariable UUID id, @Valid @RequestBody InterviewUpdate r) {
        return hiring.update(id, r);
    }

    @GetMapping("/interviews/{id}/ics")
    ResponseEntity<byte[]> interviewIcs(@PathVariable UUID id) {
        return hiring.ics(id);
    }

    @GetMapping("/interviews/{id}/scorecards")
    List<ScorecardResponse> scorecards(@PathVariable UUID id) {
        return hiring.scorecards(id);
    }

    @PutMapping("/interviews/{id}/scorecard")
    @Operation(summary = "My scorecard for this interview; submit=true locks it")
    ScorecardResponse saveScorecard(@PathVariable UUID id, @Valid @RequestBody ScorecardRequest r) {
        return hiring.saveScorecard(id, r);
    }

    // ---------- Offers ----------

    @GetMapping("/offers")
    List<OfferResponse> offers(@RequestParam(required = false) UUID applicationId) {
        return hiring.offers(applicationId);
    }

    @PostMapping("/offers")
    @ResponseStatus(HttpStatus.CREATED)
    OfferResponse createOffer(@Valid @RequestBody OfferRequest r) {
        return hiring.createOffer(r);
    }

    @GetMapping("/offers/{id}")
    OfferResponse offer(@PathVariable UUID id) {
        return hiring.offer(id);
    }

    @PutMapping("/offers/{id}")
    OfferResponse updateOffer(@PathVariable UUID id, @Valid @RequestBody OfferRequest r) {
        return hiring.updateOffer(id, r);
    }

    @DeleteMapping("/offers/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteOffer(@PathVariable UUID id) {
        hiring.deleteOffer(id);
    }

    @PostMapping("/offers/{id}/approve")
    OfferResponse approveOffer(@PathVariable UUID id) {
        return hiring.approveOffer(id);
    }

    @PostMapping("/offers/{id}/send")
    OfferResponse sendOffer(@PathVariable UUID id) {
        return hiring.sendOffer(id);
    }

    @GetMapping("/offers/{id}/letter")
    ResponseEntity<byte[]> letter(@PathVariable UUID id) {
        return hiring.letter(id);
    }

    @PostMapping("/offers/{id}/convert")
    @Operation(summary = "Accepted offer to employee: record, contract, documents, onboarding, invite on start date")
    ConvertResponse convert(@PathVariable UUID id, @Valid @RequestBody ConvertRequest r) {
        return hiring.convert(id, r);
    }
}
