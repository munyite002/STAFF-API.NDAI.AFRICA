package com.ndai.staff.recruitment;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ndai.staff.recruitment.MatchScorer.Requirements;
import com.ndai.staff.recruitment.MatchScorer.Weights;
import com.ndai.staff.recruitment.RecruitmentRecords.JobStatus;
import com.ndai.staff.recruitment.RecruitmentRecords.OfferStatus;
import com.ndai.staff.recruitment.RecruitmentRecords.StageKind;
import com.ndai.staff.recruitment.RecruitmentRecords.TeamRole;
import com.ndai.staff.recruitment.RecruitmentRecords.Visibility;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Request and response shapes for the careers module. */
final class RecruitmentDtos {

    private RecruitmentDtos() {
    }

    enum SendEmail { NOW, LATER, NO }

    enum RejectReason { NOT_A_FIT, FAILED_KNOCKOUT, POSITION_FILLED, NO_RESPONSE, OTHER }

    enum BulkAction { MOVE, REJECT, TAG, ASSIGN }

    enum Recommendation { STRONG_YES, YES, NO, STRONG_NO }

    // ---------- Settings ----------

    record StageTemplate(@NotBlank @Size(max = 60) String name, @NotNull StageKind kind, @NotBlank @Size(max = 30) String candidateLabel,
                         @Size(max = 40) String emailTemplate) {
    }

    record EmailTemplate(@NotBlank @Size(max = 255) String subject, @NotBlank @Size(max = 10000) String body) {
    }

    /** Send only what changes. */
    record SettingsRequest(Boolean approvalRequired, Boolean autoRejectKnockouts, @Min(0) @Max(100) Integer shortlistThreshold,
                           @Min(1) @Max(20) Integer shortlistMultiplier, @Min(1) @Max(120) Integer applicationRetentionMonths,
                           @Min(1) @Max(120) Integer talentPoolRetentionMonths, @Min(0) @Max(30) Integer regretDelayDays,
                           Boolean notifyManagerInternal, Weights defaultWeights, @Valid List<StageTemplate> stageTemplate,
                           Map<String, @Valid EmailTemplate> emailTemplates, List<@NotBlank @Size(max = 80) String> scorecardCriteria,
                           @Size(max = 5000) String privacyNotice) {
    }

    record SettingsResponse(boolean approvalRequired, boolean autoRejectKnockouts, int shortlistThreshold, int shortlistMultiplier,
                            int applicationRetentionMonths, int talentPoolRetentionMonths, int regretDelayDays,
                            boolean notifyManagerInternal, Weights defaultWeights, List<StageTemplate> stageTemplate,
                            Map<String, EmailTemplate> emailTemplates, List<String> emailVariables, List<String> scorecardCriteria,
                            String privacyNotice) {
    }

    record IntegrationRequest(@Pattern(regexp = "^[a-z0-9-]{2,60}$") String publicSlug,
                              @Pattern(regexp = "^$|^https://\\S+$", message = "a https:// address") @Size(max = 500) String careersPageUrl,
                              @Pattern(regexp = "^$|^https://\\S*\\{slug}\\S*$", message = "a https:// address containing {slug}")
                              @Size(max = 500) String jobDetailUrlPattern,
                              @Pattern(regexp = "^$|^[a-z0-9.-]+\\.[a-z]{2,}$", message = "a host name like jobs.example.com")
                              String customApplyDomain,
                              @Pattern(regexp = "^$|^https://\\S+$", message = "a https:// address") @Size(max = 500) String webhookUrl,
                              /** True makes a new webhook secret; it is shown once in the response. */
                              Boolean rotateWebhookSecret,
                              @Size(max = 500) String logoUrl,
                              @Pattern(regexp = "^$|^#[0-9a-fA-F]{6}$") String brandColor) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record IntegrationResponse(String publicSlug, String careersPageUrl, String jobDetailUrlPattern, String customApplyDomain,
                               String dnsInstructions, String webhookUrl, boolean webhookSecretSet,
                               /** Only right after it was made. */
                               String webhookSecret, String logoUrl, String brandColor, String publicApiBase, String jobsUrl,
                               List<WebhookView> recentDeliveries) {
    }

    record WebhookView(String event, String status, Integer statusCode, int attempts, String lastError, Instant createdAt,
                       Instant deliveredAt) {
    }

    record TestWebhookResponse(boolean ok, Integer statusCode, String error) {
    }

    record BankQuestionRequest(@NotNull @Valid FormRules.Question question) {
    }

    record BankQuestionResponse(UUID id, FormRules.Question question) {
    }

    record SkillRequest(@NotBlank @Pattern(regexp = "^[a-z0-9_+#.]{1,60}$") String canonical, @NotBlank @Size(max = 80) String label,
                        List<@NotBlank @Size(max = 80) String> synonyms) {
    }

    record SkillResponse(UUID id, String canonical, String label, List<String> synonyms) {
    }

    // ---------- Jobs ----------

    /** Create: title is required. Update: send only what changes. */
    record JobRequest(@Size(min = 2, max = 160) String title,
                      @Pattern(regexp = "^[a-z0-9-]{2,160}$") String slug,
                      @Pattern(regexp = "^[A-Z0-9-]{2,40}$") String referenceCode,
                      UUID departmentId, UUID positionId, UUID hiringManagerId,
                      @Min(1) @Max(500) Integer openings,
                      List<@NotBlank @Size(max = 80) String> locations,
                      @Pattern(regexp = "ONSITE|HYBRID|REMOTE") String workplaceType,
                      @Pattern(regexp = "FULL_TIME|PART_TIME|CONTRACT|INTERNSHIP|ATTACHMENT") String employmentType,
                      @Min(1) @Max(120) Integer contractMonths,
                      @DecimalMin("0") BigDecimal salaryMin, @DecimalMin("0") BigDecimal salaryMax,
                      @Pattern(regexp = "^[A-Z]{3}$") String salaryCurrency,
                      @Pattern(regexp = "MONTH|YEAR") String salaryPeriod,
                      Boolean showSalary,
                      @Size(max = 300) String summary,
                      @Size(max = 100_000) String descriptionHtml,
                      Requirements requirements,
                      Weights scoringWeights,
                      @Min(0) @Max(100) Integer shortlistThreshold,
                      @Min(1) @Max(500) Integer shortlistSize,
                      Visibility visibility,
                      Instant deadlineAt,
                      Boolean autoClose,
                      LocalDate targetStartDate,
                      Boolean autoRejectKnockouts,
                      Boolean blindReview) {
    }

    record JobPermissions(boolean canEdit, boolean canPublish, boolean canApprove, boolean canSeeApplicants) {
    }

    record JobResponse(UUID id, String slug, String referenceCode, String title, UUID departmentId, String departmentName,
                       UUID positionId, UUID hiringManagerId, int openings, int filledCount, List<String> locations,
                       String workplaceType, String employmentType, Integer contractMonths, BigDecimal salaryMin,
                       BigDecimal salaryMax, String salaryCurrency, String salaryPeriod, boolean showSalary, String summary,
                       String descriptionHtml, Requirements requirements, Weights scoringWeights, int shortlistThreshold,
                       Integer shortlistSize, Visibility visibility, JobStatus status, Instant publishedAt, Instant deadlineAt,
                       boolean autoClose, LocalDate targetStartDate, boolean autoRejectKnockouts, boolean blindReview,
                       Instant approvedAt, Instant closedAt, Instant createdAt, String applyUrl, Map<String, Long> stageCounts,
                       JobPermissions permissions) {
    }

    record StageDto(UUID id, @NotBlank @Size(max = 60) String name, @NotNull StageKind kind,
                    @NotBlank @Size(max = 30) String candidateLabel, @Size(max = 40) String emailTemplate) {
    }

    record TeamMemberDto(@NotNull UUID employeeId, @NotNull TeamRole role, String name) {
    }

    record FormResponse(int version, FormRules.Form form, boolean locked) {
    }

    record JobStats(long total, long newToday, Map<String, Long> byStage, Map<String, Long> byBucket, Map<String, Long> byEligibility,
                    Map<String, Long> bySource) {
    }

    record RescoreResponse(int rescored, String scoringVersion) {
    }

    record HomeSummary(List<HomeJob> openJobs, long newApplicationsToday, long interviewsThisWeek, long offersPending) {
    }

    record HomeJob(UUID id, String title, JobStatus status, Instant deadlineAt, Map<String, Long> stageCounts) {
    }

    // ---------- Applications ----------

    record ApplicationRow(UUID id, UUID candidateId, String name, String referenceNo, UUID stageId, String stageName,
                          StageKind stageKind, Integer matchScore, String matchBucket, String eligibility, boolean suggested,
                          String source, String location, Double yearsExperience, List<String> tags, UUID reviewerId,
                          Instant submittedAt) {
    }

    record CandidateCard(UUID id, String name, String email, String phone, String location, String currentTitle,
                         String currentEmployer, String linkedinUrl, String portfolioUrl, boolean blind) {
    }

    record FileView(UUID fileId, String kind, String fileName, String mime, long size, String questionKey) {
    }

    record HistoryView(String from, String to, String reason, UUID actorId, Instant at) {
    }

    record EmailView(String templateKey, String subject, String status, Instant sendAfter, Instant sentAt) {
    }

    record OtherApplication(UUID id, UUID jobId, String jobTitle, String stageName, Instant submittedAt) {
    }

    record ApplicationPermissions(boolean canMove, boolean canSeePay, boolean canNote, boolean canSchedule, boolean canOffer) {
    }

    record ApplicationDetail(UUID id, UUID jobId, String jobTitle, CandidateCard candidate, String referenceNo, UUID stageId,
                             String stageName, StageKind stageKind, String eligibility, List<String> knockoutFailures,
                             Integer matchScore, String matchBucket, Object matchBreakdown, String scoringVersion,
                             Map<String, Object> answers, List<FileView> files, String cvTextStatus, List<String> tags,
                             UUID reviewerId, String source, Map<String, String> utm, UUID referrerEmployeeId,
                             String rejectReason, Instant submittedAt, Instant withdrawnAt, Instant hiredAt, UUID employeeId,
                             List<HistoryView> history, List<OtherApplication> otherApplications, List<EmailView> emails,
                             ApplicationPermissions permissions) {
    }

    record MoveRequest(@NotNull UUID stageId, @Size(max = 500) String reason, RejectReason rejectReason, SendEmail sendEmail) {
    }

    record BulkRequest(@NotEmpty @Size(max = 500) List<UUID> ids, @NotNull BulkAction action, UUID stageId,
                       RejectReason rejectReason, SendEmail sendEmail, @Size(max = 40) String tag, UUID reviewerId) {
    }

    record BulkResponse(int updated) {
    }

    record ExportRequest(@NotEmpty @Size(max = 2000) List<UUID> ids) {
    }

    record NoteRequest(@NotBlank @Size(max = 5000) String body, List<UUID> mentions) {
    }

    record NoteResponse(UUID id, UUID authorId, String authorName, String body, List<UUID> mentions, Instant createdAt,
                        Instant updatedAt) {
    }

    // ---------- Candidates, pool, referrals, internal ----------

    record CandidateRow(UUID id, String name, String email, String phone, String location, BigDecimal yearsExperience,
                        List<String> skills, List<String> tags, boolean talentPool, Instant retentionUntil, int applications,
                        Instant lastAppliedAt) {
    }

    record CandidateDetail(CandidateRow candidate, String linkedinUrl, String portfolioUrl, String currentTitle,
                           String currentEmployer, List<OtherApplication> applications) {
    }

    record PoolInviteRequest(@NotNull UUID jobId) {
    }

    record ReferralLink(String code, List<ReferralJob> jobs) {
    }

    record ReferralJob(UUID jobId, String title, String referralUrl) {
    }

    record MyReferral(String candidateName, String jobTitle, String stage, Instant submittedAt) {
    }

    record InternalJob(UUID id, String slug, String title, String department, List<String> locations, String workplaceType,
                       String employmentType, String summary, String descriptionHtml, Instant deadlineAt, Visibility visibility,
                       String referralUrl, boolean applied) {
    }

    record InternalApplyRequest(Map<String, Object> answers, UUID cvUploadId) {
    }

    // ---------- Interviews, scorecards, offers ----------

    record InterviewRequest(@NotNull UUID applicationId, @NotBlank @Size(max = 80) String round, @NotNull Instant startsAt,
                            @Min(5) @Max(600) int durationMin, @NotNull @Pattern(regexp = "ONSITE|VIDEO|PHONE") String mode,
                            @Size(max = 255) String venue, @Pattern(regexp = "^$|^https://\\S+$") @Size(max = 500) String meetingUrl,
                            @NotEmpty List<UUID> panel, Boolean notifyCandidate) {
    }

    /** Send only what changes; status CANCELLED or COMPLETED. */
    record InterviewUpdate(@Size(max = 80) String round, Instant startsAt, @Min(5) @Max(600) Integer durationMin,
                           @Pattern(regexp = "ONSITE|VIDEO|PHONE") String mode, @Size(max = 255) String venue,
                           @Pattern(regexp = "^$|^https://\\S+$") @Size(max = 500) String meetingUrl, List<UUID> panel,
                           @Pattern(regexp = "SCHEDULED|CANCELLED|COMPLETED") String status, Boolean notifyCandidate) {
    }

    record PanelistView(UUID employeeId, String name, boolean submitted) {
    }

    record InterviewResponse(UUID id, UUID applicationId, String candidateName, UUID jobId, String jobTitle, String round,
                             Instant startsAt, int durationMin, String mode, String venue, String meetingUrl, String status,
                             List<PanelistView> panel, List<String> criteria, boolean mySubmitted) {
    }

    record ScorecardRequest(Map<String, @Min(1) @Max(5) Integer> ratings, Recommendation recommendation,
                            @Size(max = 5000) String comments, boolean submit) {
    }

    record ScorecardResponse(UUID employeeId, String name, Map<String, Integer> ratings, String recommendation, String comments,
                             Instant submittedAt) {
    }

    record OfferRequest(@NotNull UUID applicationId, UUID positionId, @NotBlank @Size(max = 160) String positionTitle,
                        @NotNull @DecimalMin("0") BigDecimal salary, @Pattern(regexp = "^[A-Z]{3}$") String currency,
                        @NotNull LocalDate startDate,
                        @NotNull @Pattern(regexp = "PERMANENT|FIXED_TERM|CASUAL|INTERN|CONSULTANT") String contractType,
                        @Min(0) @Max(12) int probationMonths, @NotNull Instant expiresAt) {
    }

    record OfferResponse(UUID id, UUID applicationId, String candidateName, String jobTitle, UUID positionId, String positionTitle,
                         BigDecimal salary, String currency, LocalDate startDate, String contractType, int probationMonths,
                         Instant expiresAt, OfferStatus status, UUID letterFileId, Instant sentAt, Instant decidedAt) {
    }

    record ConvertRequest(@Email @Size(max = 255) String workEmail, UUID departmentId, UUID locationId, UUID managerId,
                          /** For FIXED_TERM / CONSULTANT offers. */ LocalDate contractEndDate) {
    }

    record ConvertResponse(UUID employeeId, LocalDate inviteOn, boolean openingsFilled) {
    }

    // ---------- Reports ----------

    record JobReport(UUID jobId, String title, long applications, long hired, Double averageScore) {
    }

    record StageConversion(String stage, long reached, double percentOfApplicants) {
    }

    record RecruitmentReport(LocalDate from, LocalDate to, long applications, List<JobReport> byJob, Map<String, Long> bySource,
                             List<StageConversion> stageConversion, Double averageDaysToHire, Map<String, Long> scoreDistribution) {
    }

    // ---------- Public (no login) ----------

    record PublicOrg(String name, String slug, String logoUrl, String brandColor, String careersPageUrl, String privacyNotice) {
    }

    record PublicSalary(BigDecimal min, BigDecimal max, String currency, String period) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record PublicJob(String slug, String title, String department, List<String> locations, String workplaceType,
                     String employmentType, String summary, PublicSalary salary, Instant postedAt, Instant deadlineAt,
                     String detailUrl, String applyUrl,
                     // detail only
                     String descriptionHtml, PublicRequirements requirements, Integer openings, Map<String, Object> jsonLd) {
    }

    record PublicRequirements(String minEducation, Double minYears, List<String> requiredSkills, List<String> niceToHave,
                              List<String> certifications, List<String> languages) {
    }

    record PublicMeta(int page, int pageSize, long total) {
    }

    record PublicList(List<PublicJob> data, PublicMeta meta) {
    }

    record PublicOne(PublicJob data) {
    }

    record PublicGone(String status, String title, String otherJobsUrl) {
    }

    record CoreFields(List<String> required, List<String> cvTypes, List<String> otherTypes, int maxFileMb, int maxOtherFiles) {
    }

    record PublicForm(int version, String orgName, String jobTitle, String jobSummary, CoreFields core,
                      List<FormRules.Question> questions, String privacyNotice, boolean captchaRequired) {
    }

    record UploadResponse(UUID uploadId, String fileName, long size, Instant expiresAt) {
    }

    record FileRef(@NotNull UUID uploadId, @Size(max = 60) String questionKey) {
    }

    record SubmitRequest(@NotBlank @Size(max = 80) String firstName, @NotBlank @Size(max = 80) String lastName,
                         @NotBlank @Email @Size(max = 255) String email, @NotBlank @Size(max = 20) String phone,
                         @NotBlank @Size(max = 120) String location, @NotNull UUID cvUploadId,
                         Map<String, Object> answers, @Size(max = 5) List<@Valid FileRef> files,
                         @AssertTrue(message = "Accept the privacy notice to apply") boolean consent, boolean talentPool,
                         @Size(max = 4096) String captchaToken, @Size(max = 40) String src, Map<String, String> utm,
                         @Size(max = 20) String ref,
                         /** Honeypot: leave empty. */ String website) {
    }

    record SubmitResponse(String referenceNo) {
    }

    record TokenRequest(@NotBlank @Size(max = 100) String token) {
    }

    record CvUpdateRequest(@NotBlank @Size(max = 100) String token, @NotNull UUID uploadId) {
    }

    record PublicInterview(UUID id, String round, Instant startsAt, int durationMin, String mode, String venue, String meetingUrl) {
    }

    /** orgSlug and jobSlug let the status page upload a new CV through the job's uploads route. */
    record StatusResponse(String referenceNo, String orgName, String orgSlug, String jobSlug, String jobTitle, String stage,
                          Instant submittedAt, boolean withdrawn, boolean deleteRequested, boolean canWithdraw, boolean canUpdateCv,
                          List<PublicInterview> interviews, String careersPageUrl) {
    }

    record RenewResponse(Instant keptUntil) {
    }

    record OfferView(String orgName, String candidateName, String jobTitle, String positionTitle, BigDecimal salary,
                     String currency, LocalDate startDate, String contractType, int probationMonths, Instant expiresAt,
                     OfferStatus status, Instant decidedAt) {
    }

    record DecisionRequest(@NotNull Boolean accept) {
    }

    record DomainResponse(String orgSlug) {
    }
}
