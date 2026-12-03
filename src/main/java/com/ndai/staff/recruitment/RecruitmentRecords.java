package com.ndai.staff.recruitment;

import com.ndai.staff.common.FieldCrypto;
import com.ndai.staff.common.TenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Careers tables (V4). JSON columns are text, parsed with {@link com.ndai.staff.common.Json}. */
final class RecruitmentRecords {

    private RecruitmentRecords() {
    }

    enum JobStatus { DRAFT, PENDING_APPROVAL, PUBLISHED, PAUSED, CLOSED, ARCHIVED }

    enum Visibility { PUBLIC, INTERNAL, BOTH }

    enum StageKind { ACTIVE, HIRED, REJECTED, WITHDRAWN, ON_HOLD }

    enum TeamRole { RECRUITER, HIRING_MANAGER, INTERVIEWER }

    enum OfferStatus { DRAFT, APPROVED, SENT, ACCEPTED, DECLINED, EXPIRED }

    @Entity(name = "RecruitmentSettings")
    @Table(name = "recruitment_settings")
    static class Settings extends TenantEntity {
        @Column(name = "approval_required") boolean approvalRequired;
        @Column(name = "auto_reject_knockouts") boolean autoRejectKnockouts;
        @Column(name = "shortlist_threshold") int shortlistThreshold = 70;
        @Column(name = "shortlist_multiplier") int shortlistMultiplier = 3;
        @Column(name = "application_retention_months") int applicationRetentionMonths = 12;
        @Column(name = "talent_pool_retention_months") int talentPoolRetentionMonths = 24;
        @Column(name = "regret_delay_days") int regretDelayDays = 2;
        @Column(name = "notify_manager_internal") boolean notifyManagerInternal;
        @Column(name = "default_weights", nullable = false) String defaultWeights;
        @Column(name = "stage_template", nullable = false) String stageTemplate;
        @Column(name = "email_templates", nullable = false) String emailTemplates;
        @Column(name = "scorecard_criteria", nullable = false) String scorecardCriteria;
        @Column(name = "privacy_notice") String privacyNotice;
        @Column(name = "public_slug", nullable = false) String publicSlug;
        @Column(name = "careers_page_url") String careersPageUrl;
        @Column(name = "job_detail_url_pattern") String jobDetailUrlPattern;
        @Column(name = "custom_apply_domain") String customApplyDomain;
        @Column(name = "webhook_url") String webhookUrl;
        @Convert(converter = FieldCrypto.Encrypted.class)
        @Column(name = "webhook_secret") String webhookSecret;
        @Column(nullable = false) String branding = "{}";
        @Column(name = "created_at", nullable = false, updatable = false) Instant createdAt = Instant.now();
        @Column(name = "updated_at", nullable = false) Instant updatedAt = Instant.now();

        @PreUpdate
        void touch() {
            updatedAt = Instant.now();
        }
    }

    @Entity(name = "Job")
    @Table(name = "jobs")
    static class Job extends TenantEntity {
        @Column(nullable = false) String slug;
        @Column(name = "reference_code", nullable = false) String referenceCode;
        @Column(nullable = false) String title;
        @Column(name = "department_id") UUID departmentId;
        @Column(name = "position_id") UUID positionId;
        @Column(name = "hiring_manager_id") UUID hiringManagerId;
        int openings = 1;
        @Column(name = "filled_count") int filledCount;
        /** JSON list of location names. */
        @Column(nullable = false) String locations = "[]";
        @Column(name = "workplace_type", nullable = false) String workplaceType = "ONSITE";
        @Column(name = "employment_type", nullable = false) String employmentType = "FULL_TIME";
        @Column(name = "contract_months") Integer contractMonths;
        @Column(name = "salary_min") BigDecimal salaryMin;
        @Column(name = "salary_max") BigDecimal salaryMax;
        @Column(name = "salary_currency", nullable = false) String salaryCurrency = "KES";
        @Column(name = "salary_period", nullable = false) String salaryPeriod = "MONTH";
        @Column(name = "show_salary") boolean showSalary;
        String summary;
        /** Sanitized HTML (allowlist), safe to serve. */
        @Column(name = "description_html") String descriptionHtml;
        /** MatchScorer.Requirements as JSON. */
        @Column(nullable = false) String requirements = "{}";
        @Column(name = "requirements_version") int requirementsVersion = 1;
        /** MatchScorer.Weights as JSON. */
        @Column(name = "scoring_weights", nullable = false) String scoringWeights;
        @Column(name = "shortlist_threshold") int shortlistThreshold = 70;
        @Column(name = "shortlist_size") Integer shortlistSize;
        @Column(nullable = false) @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
        Visibility visibility = Visibility.PUBLIC;
        @Column(nullable = false) @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
        JobStatus status = JobStatus.DRAFT;
        @Column(name = "published_at") Instant publishedAt;
        @Column(name = "deadline_at") Instant deadlineAt;
        @Column(name = "auto_close") boolean autoClose = true;
        @Column(name = "target_start_date") LocalDate targetStartDate;
        @Column(name = "auto_reject_knockouts") boolean autoRejectKnockouts;
        @Column(name = "blind_review") boolean blindReview;
        @Column(name = "approved_by") UUID approvedBy;
        @Column(name = "approved_at") Instant approvedAt;
        @Column(name = "closed_at") Instant closedAt;
        @Column(name = "created_by") UUID createdBy;
        @Column(name = "created_at", nullable = false, updatable = false) Instant createdAt = Instant.now();
        @Column(name = "updated_at", nullable = false) Instant updatedAt = Instant.now();

        @PreUpdate
        void touch() {
            updatedAt = Instant.now();
        }

        /** Max suggested shortlist size: set on the job, else multiplier x openings. */
        int shortlistCap(int multiplier) {
            return shortlistSize != null ? shortlistSize : multiplier * Math.max(1, openings);
        }
    }

    @Entity(name = "JobTeamMember")
    @Table(name = "job_team")
    static class TeamMember extends TenantEntity {
        @Column(name = "job_id", nullable = false) UUID jobId;
        @Column(name = "employee_id", nullable = false) UUID employeeId;
        @Column(nullable = false) @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING) TeamRole role;
    }

    @Entity(name = "JobForm")
    @Table(name = "job_forms")
    static class JobForm extends TenantEntity {
        @Column(name = "job_id", nullable = false) UUID jobId;
        int version;
        /** FormRules.Form as JSON. */
        @Column(nullable = false) String definition;
        @Column(name = "created_at", nullable = false, updatable = false) Instant createdAt = Instant.now();
    }

    @Entity(name = "JobStage")
    @Table(name = "job_stages")
    static class Stage extends TenantEntity {
        @Column(name = "job_id", nullable = false) UUID jobId;
        @Column(nullable = false) String name;
        int position;
        @Column(nullable = false) @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING) StageKind kind;
        @Column(name = "candidate_label", nullable = false) String candidateLabel;
        @Column(name = "email_template") String emailTemplate;
    }

    @Entity(name = "QuestionBankItem")
    @Table(name = "question_bank")
    static class BankQuestion extends TenantEntity {
        @Column(nullable = false) String label;
        /** FormRules.Question as JSON. */
        @Column(nullable = false) String definition;
        @Column(name = "created_at", nullable = false, updatable = false) Instant createdAt = Instant.now();
        @Column(name = "updated_at", nullable = false) Instant updatedAt = Instant.now();

        @PreUpdate
        void touch() {
            updatedAt = Instant.now();
        }
    }

    @Entity(name = "DictionarySkill")
    @Table(name = "skills_dictionary")
    static class Skill extends TenantEntity {
        @Column(nullable = false) String canonical;
        @Column(nullable = false) String label;
        @JdbcTypeCode(SqlTypes.ARRAY) @Column(columnDefinition = "text[]", nullable = false) String[] synonyms = new String[0];
    }

    @Entity(name = "Candidate")
    @Table(name = "candidates")
    static class Candidate extends TenantEntity {
        @Column(nullable = false) String email;
        @Column(name = "first_name", nullable = false) String firstName;
        @Column(name = "last_name", nullable = false) String lastName;
        String phone;
        String location;
        @Column(name = "linkedin_url") String linkedinUrl;
        @Column(name = "portfolio_url") String portfolioUrl;
        @Column(name = "current_title") String currentTitle;
        @Column(name = "current_employer") String currentEmployer;
        @Column(name = "years_experience") BigDecimal yearsExperience;
        @JdbcTypeCode(SqlTypes.ARRAY) @Column(columnDefinition = "text[]", nullable = false) String[] skills = new String[0];
        @JdbcTypeCode(SqlTypes.ARRAY) @Column(columnDefinition = "text[]", nullable = false) String[] tags = new String[0];
        @Column(name = "talent_pool_consent") boolean talentPoolConsent;
        @Column(name = "consent_at") Instant consentAt;
        @Column(name = "retention_until") Instant retentionUntil;
        @Column(name = "renew_token_hash") String renewTokenHash;
        @Column(name = "renewal_sent_at") Instant renewalSentAt;
        @Column(name = "source_first") String sourceFirst;
        @Column(name = "employee_id") UUID employeeId;
        @Column(name = "anonymized_at") Instant anonymizedAt;
        @Column(name = "created_at", nullable = false, updatable = false) Instant createdAt = Instant.now();
        @Column(name = "updated_at", nullable = false) Instant updatedAt = Instant.now();

        @PreUpdate
        void touch() {
            updatedAt = Instant.now();
        }

        String name() {
            return firstName + " " + lastName;
        }
    }

    @Entity(name = "Application")
    @Table(name = "applications")
    static class Application extends TenantEntity {
        @Column(name = "candidate_id", nullable = false) UUID candidateId;
        @Column(name = "job_id", nullable = false) UUID jobId;
        @Column(name = "form_version") int formVersion;
        /** Map of question key to answer, as JSON. */
        @Column(nullable = false) String answers = "{}";
        @Column(name = "stage_id", nullable = false) UUID stageId;
        @Column(nullable = false) String source;
        String utm;
        @Column(name = "referrer_employee_id") UUID referrerEmployeeId;
        @Column(name = "reference_no", nullable = false) String referenceNo;
        @Column(name = "status_token_hash", nullable = false) String statusTokenHash;
        @Column(nullable = false) String eligibility = "ELIGIBLE";
        /** JSON list of failed knockout labels. */
        @Column(name = "knockout_failures") String knockoutFailures;
        @Column(name = "match_score") Integer matchScore;
        @Column(name = "match_bucket") String matchBucket;
        @Column(name = "match_breakdown") String matchBreakdown;
        @Column(name = "scoring_version") String scoringVersion;
        @Column(name = "cv_file_id") UUID cvFileId;
        @Column(name = "cv_text") String cvText;
        @Column(name = "cv_text_status") String cvTextStatus;
        @JdbcTypeCode(SqlTypes.ARRAY) @Column(columnDefinition = "text[]", nullable = false) String[] tags = new String[0];
        @Column(name = "reviewer_id") UUID reviewerId;
        @Column(name = "reject_reason") String rejectReason;
        @Column(name = "auto_reject_at") Instant autoRejectAt;
        @Column(name = "submitted_at", nullable = false) Instant submittedAt = Instant.now();
        @Column(name = "withdrawn_at") Instant withdrawnAt;
        @Column(name = "hired_at") Instant hiredAt;
        @Column(name = "employee_id") UUID employeeId;
        @Column(name = "invite_on") LocalDate inviteOn;
        @Column(name = "invited_at") Instant invitedAt;
        @Column(name = "delete_requested_at") Instant deleteRequestedAt;
        @Column(name = "anonymized_at") Instant anonymizedAt;
        String ip;
        @Column(name = "user_agent") String userAgent;
        @Column(name = "created_at", nullable = false, updatable = false) Instant createdAt = Instant.now();
        @Column(name = "updated_at", nullable = false) Instant updatedAt = Instant.now();

        @PreUpdate
        void touch() {
            updatedAt = Instant.now();
        }
    }

    @Entity(name = "ApplicationFile")
    @Table(name = "application_files")
    static class AppFile extends TenantEntity {
        @Column(name = "application_id", nullable = false) UUID applicationId;
        @Column(nullable = false) String kind;
        @Column(name = "file_id", nullable = false) UUID fileId;
        @Column(name = "question_key") String questionKey;
        @Column(name = "created_at", nullable = false, updatable = false) Instant createdAt = Instant.now();
    }

    @Entity(name = "ApplicationUpload")
    @Table(name = "application_uploads")
    static class Upload extends TenantEntity {
        @Column(name = "job_id", nullable = false) UUID jobId;
        @Column(name = "file_id", nullable = false) UUID fileId;
        @Column(nullable = false) String kind;
        @Column(name = "expires_at", nullable = false) Instant expiresAt;
        @Column(name = "used_at") Instant usedAt;
        @Column(name = "created_at", nullable = false, updatable = false) Instant createdAt = Instant.now();
    }

    @Entity(name = "ApplicationStageHistory")
    @Table(name = "application_stage_history")
    static class StageMove extends TenantEntity {
        @Column(name = "application_id", nullable = false) UUID applicationId;
        @Column(name = "from_stage_id") UUID fromStageId;
        @Column(name = "to_stage_id", nullable = false) UUID toStageId;
        String reason;
        @Column(name = "actor_id") UUID actorId;
        @Column(nullable = false) Instant at = Instant.now();
    }

    @Entity(name = "ApplicationNote")
    @Table(name = "application_notes")
    static class Note extends TenantEntity {
        @Column(name = "application_id", nullable = false) UUID applicationId;
        @Column(name = "author_id") UUID authorId;
        @Column(nullable = false) String body;
        @JdbcTypeCode(SqlTypes.ARRAY) @Column(columnDefinition = "text[]", nullable = false) String[] mentions = new String[0];
        @Column(name = "created_at", nullable = false, updatable = false) Instant createdAt = Instant.now();
        @Column(name = "updated_at", nullable = false) Instant updatedAt = Instant.now();

        @PreUpdate
        void touch() {
            updatedAt = Instant.now();
        }
    }

    @Entity(name = "Interview")
    @Table(name = "interviews")
    static class Interview extends TenantEntity {
        @Column(name = "application_id", nullable = false) UUID applicationId;
        @Column(nullable = false) String round;
        @Column(name = "starts_at", nullable = false) Instant startsAt;
        @Column(name = "duration_min") int durationMin;
        @Column(nullable = false) String mode;
        String venue;
        @Column(name = "meeting_url") String meetingUrl;
        @Column(nullable = false) String status = "SCHEDULED";
        @Column(name = "reminded_24h_at") Instant reminded24hAt;
        @Column(name = "reminded_1h_at") Instant reminded1hAt;
        @Column(name = "scorecard_nudged_at") Instant scorecardNudgedAt;
        @Column(name = "created_by") UUID createdBy;
        @Column(name = "created_at", nullable = false, updatable = false) Instant createdAt = Instant.now();
        @Column(name = "updated_at", nullable = false) Instant updatedAt = Instant.now();

        @PreUpdate
        void touch() {
            updatedAt = Instant.now();
        }

        Instant endsAt() {
            return startsAt.plusSeconds(60L * durationMin);
        }
    }

    @Entity(name = "InterviewPanelist")
    @Table(name = "interview_panelists")
    static class Panelist extends TenantEntity {
        @Column(name = "interview_id", nullable = false) UUID interviewId;
        @Column(name = "employee_id", nullable = false) UUID employeeId;
    }

    @Entity(name = "Scorecard")
    @Table(name = "scorecards")
    static class Scorecard extends TenantEntity {
        @Column(name = "interview_id", nullable = false) UUID interviewId;
        @Column(name = "employee_id", nullable = false) UUID employeeId;
        /** Map of criterion to rating 1..5, as JSON. */
        @Column(nullable = false) String ratings = "{}";
        String recommendation;
        String comments;
        @Column(name = "submitted_at") Instant submittedAt;
        @Column(name = "created_at", nullable = false, updatable = false) Instant createdAt = Instant.now();
        @Column(name = "updated_at", nullable = false) Instant updatedAt = Instant.now();

        @PreUpdate
        void touch() {
            updatedAt = Instant.now();
        }
    }

    @Entity(name = "Offer")
    @Table(name = "offers")
    static class Offer extends TenantEntity {
        @Column(name = "application_id", nullable = false) UUID applicationId;
        @Column(name = "position_id") UUID positionId;
        @Column(name = "position_title", nullable = false) String positionTitle;
        @Column(nullable = false) BigDecimal salary;
        @Column(nullable = false) String currency = "KES";
        @Column(name = "start_date", nullable = false) LocalDate startDate;
        @Column(name = "contract_type", nullable = false) String contractType;
        @Column(name = "probation_months") int probationMonths;
        @Column(name = "expires_at", nullable = false) Instant expiresAt;
        @Column(nullable = false) @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
        OfferStatus status = OfferStatus.DRAFT;
        @Column(name = "letter_file_id") UUID letterFileId;
        @Column(name = "decision_token_hash") String decisionTokenHash;
        @Column(name = "decided_at") Instant decidedAt;
        @Column(name = "decision_ip") String decisionIp;
        @Column(name = "approved_by") UUID approvedBy;
        @Column(name = "sent_at") Instant sentAt;
        @Column(name = "created_by") UUID createdBy;
        @Column(name = "created_at", nullable = false, updatable = false) Instant createdAt = Instant.now();
        @Column(name = "updated_at", nullable = false) Instant updatedAt = Instant.now();

        @PreUpdate
        void touch() {
            updatedAt = Instant.now();
        }
    }

    @Entity(name = "CandidateEmail")
    @Table(name = "candidate_emails")
    static class CandidateEmail extends TenantEntity {
        @Column(name = "application_id") UUID applicationId;
        @Column(name = "template_key", nullable = false) String templateKey;
        @Column(nullable = false) String recipient;
        @Column(nullable = false) String subject;
        @Column(nullable = false) String body;
        @Column(name = "send_after", nullable = false) Instant sendAfter = Instant.now();
        @Column(name = "sent_at") Instant sentAt;
        /** SCHEDULED, SENT (handed to the outbox) or CANCELLED. */
        @Column(nullable = false) String status;
        @Column(name = "created_at", nullable = false, updatable = false) Instant createdAt = Instant.now();
    }

    @Entity(name = "ReferralCode")
    @Table(name = "referral_codes")
    static class ReferralCode extends TenantEntity {
        @Column(name = "employee_id", nullable = false) UUID employeeId;
        @Column(nullable = false) String code;
    }

    @Entity(name = "WebhookDelivery")
    @Table(name = "webhook_deliveries")
    static class WebhookDelivery extends TenantEntity {
        @Column(nullable = false) String event;
        @Column(nullable = false) String payload;
        int attempt;
        /** PENDING, SENT or FAILED. */
        @Column(nullable = false) String status = "PENDING";
        @Column(name = "status_code") Integer statusCode;
        @Column(name = "last_error") String lastError;
        @Column(name = "next_retry_at", nullable = false) Instant nextRetryAt = Instant.now();
        @Column(name = "delivered_at") Instant deliveredAt;
        @Column(name = "created_at", nullable = false, updatable = false) Instant createdAt = Instant.now();
    }

    // ---------- Repositories ----------

    interface SettingsRepo extends JpaRepository<Settings, UUID> {
        @Query("select s from RecruitmentSettings s")
        Optional<Settings> current();

        Optional<Settings> findByPublicSlug(String publicSlug);

        Optional<Settings> findByCustomApplyDomain(String domain);

        Optional<Settings> findByOrgId(UUID orgId);
    }

    interface JobRepo extends JpaRepository<Job, UUID> {
        @Query("select j from Job j where j.id = :id")
        Optional<Job> findInOrg(UUID id);

        Optional<Job> findBySlug(String slug);

        boolean existsBySlug(String slug);

        List<Job> findAllByOrderByCreatedAtDesc();

        List<Job> findByStatusOrderByPublishedAtDesc(JobStatus status);

        long countByReferenceCodeStartingWith(String prefix);

        boolean existsByReferenceCode(String referenceCode);
    }

    interface TeamRepo extends JpaRepository<TeamMember, UUID> {
        List<TeamMember> findByJobId(UUID jobId);

        List<TeamMember> findByEmployeeId(UUID employeeId);

        void deleteByJobId(UUID jobId);
    }

    interface FormRepo extends JpaRepository<JobForm, UUID> {
        Optional<JobForm> findFirstByJobIdOrderByVersionDesc(UUID jobId);

        Optional<JobForm> findByJobIdAndVersion(UUID jobId, int version);
    }

    interface StageRepo extends JpaRepository<Stage, UUID> {
        List<Stage> findByJobIdOrderByPosition(UUID jobId);
    }

    interface BankRepo extends JpaRepository<BankQuestion, UUID> {
        List<BankQuestion> findAllByOrderByLabel();
    }

    interface SkillRepo extends JpaRepository<Skill, UUID> {
        List<Skill> findAllByOrderByLabel();

        long count();
    }

    interface CandidateRepo extends JpaRepository<Candidate, UUID> {
        @Query("select c from Candidate c where lower(c.email) = lower(:email)")
        Optional<Candidate> findByEmail(String email);

        @Query("select c from Candidate c where c.anonymizedAt is null and (:q is null or lower(c.firstName) like :q"
                + " or lower(c.lastName) like :q or lower(c.email) like :q) order by c.createdAt desc")
        List<Candidate> search(String q);

        @Query("select c from Candidate c where c.talentPoolConsent = true and c.anonymizedAt is null"
                + " and c.retentionUntil > :now order by c.updatedAt desc")
        List<Candidate> pool(Instant now);

        Optional<Candidate> findByRenewTokenHash(String hash);

        List<Candidate> findByAnonymizedAtIsNull();
    }

    interface ApplicationRepo extends JpaRepository<Application, UUID> {
        @Query("select a from Application a where a.id = :id")
        Optional<Application> findInOrg(UUID id);

        List<Application> findByJobIdOrderBySubmittedAtDesc(UUID jobId);

        List<Application> findByCandidateIdOrderBySubmittedAtDesc(UUID candidateId);

        Optional<Application> findByJobIdAndCandidateId(UUID jobId, UUID candidateId);

        Optional<Application> findByStatusTokenHash(String hash);

        boolean existsByJobId(UUID jobId);

        boolean existsByReferenceNo(String referenceNo);

        List<Application> findByReferrerEmployeeIdOrderBySubmittedAtDesc(UUID employeeId);

        List<Application> findByAutoRejectAtBefore(Instant now);

        List<Application> findByInviteOnLessThanEqualAndInvitedAtIsNull(LocalDate day);

        List<Application> findBySubmittedAtBetween(Instant from, Instant to);

        long countByJobIdAndSubmittedAtAfter(UUID jobId, Instant after);

        long countByJobId(UUID jobId);
    }

    interface AppFileRepo extends JpaRepository<AppFile, UUID> {
        List<AppFile> findByApplicationId(UUID applicationId);
    }

    interface UploadRepo extends JpaRepository<Upload, UUID> {
        List<Upload> findByUsedAtIsNullAndExpiresAtBefore(Instant now);
    }

    interface StageMoveRepo extends JpaRepository<StageMove, UUID> {
        List<StageMove> findByApplicationIdOrderByAt(UUID applicationId);

        List<StageMove> findByApplicationIdIn(Collection<UUID> applicationIds);
    }

    interface NoteRepo extends JpaRepository<Note, UUID> {
        List<Note> findByApplicationIdOrderByCreatedAt(UUID applicationId);

        void deleteByApplicationId(UUID applicationId);
    }

    interface InterviewRepo extends JpaRepository<Interview, UUID> {
        List<Interview> findByApplicationIdOrderByStartsAt(UUID applicationId);

        List<Interview> findByStatusAndStartsAtBetween(String status, Instant from, Instant to);

        List<Interview> findByStartsAtBetweenOrderByStartsAt(Instant from, Instant to);
    }

    interface PanelistRepo extends JpaRepository<Panelist, UUID> {
        List<Panelist> findByInterviewId(UUID interviewId);

        List<Panelist> findByEmployeeId(UUID employeeId);

        void deleteByInterviewId(UUID interviewId);

        @Query("select count(p) > 0 from InterviewPanelist p, Interview i where p.interviewId = i.id"
                + " and i.applicationId = :applicationId and p.employeeId = :employeeId")
        boolean onPanel(UUID applicationId, UUID employeeId);
    }

    interface ScorecardRepo extends JpaRepository<Scorecard, UUID> {
        List<Scorecard> findByInterviewId(UUID interviewId);

        Optional<Scorecard> findByInterviewIdAndEmployeeId(UUID interviewId, UUID employeeId);
    }

    interface OfferRepo extends JpaRepository<Offer, UUID> {
        List<Offer> findByApplicationIdOrderByCreatedAtDesc(UUID applicationId);

        Optional<Offer> findByDecisionTokenHash(String hash);

        List<Offer> findByStatusAndExpiresAtBefore(OfferStatus status, Instant now);

        List<Offer> findAllByOrderByCreatedAtDesc();
    }

    interface CandidateEmailRepo extends JpaRepository<CandidateEmail, UUID> {
        List<CandidateEmail> findByApplicationIdOrderByCreatedAt(UUID applicationId);

        List<CandidateEmail> findTop100ByStatusAndSendAfterBefore(String status, Instant now);

        void deleteByApplicationId(UUID applicationId);
    }

    interface ReferralRepo extends JpaRepository<ReferralCode, UUID> {
        Optional<ReferralCode> findByEmployeeId(UUID employeeId);

        Optional<ReferralCode> findByCode(String code);
    }

    interface WebhookRepo extends JpaRepository<WebhookDelivery, UUID> {
        List<WebhookDelivery> findTop50ByStatusAndNextRetryAtBeforeOrderByCreatedAt(String status, Instant now);

        List<WebhookDelivery> findTop20ByOrderByCreatedAtDesc();
    }
}
