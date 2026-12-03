package com.ndai.staff.recruitment;

import com.ndai.staff.audit.AuditService;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.Json;
import com.ndai.staff.common.TenantEntity;
import com.ndai.staff.employee.Employee;
import com.ndai.staff.employee.EmployeeRepository;
import com.ndai.staff.inbox.Event;
import com.ndai.staff.inbox.InboxService;
import com.ndai.staff.org.Department;
import com.ndai.staff.org.OrgRepositories.DepartmentRepository;
import com.ndai.staff.org.OrgRepositories.PositionRepository;
import com.ndai.staff.recruitment.MatchScorer.Requirements;
import com.ndai.staff.recruitment.MatchScorer.Weights;
import com.ndai.staff.recruitment.RecruitmentDtos.*;
import com.ndai.staff.recruitment.RecruitmentRecords.*;
import com.ndai.staff.security.CurrentUser;
import com.ndai.staff.security.Role;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import tools.jackson.core.type.TypeReference;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Jobs, their forms, stages and team; recruitment settings and the website integration (spec 3, 6.3). */
@Service
class JobService {

    private final JobRepo jobs;
    private final StageRepo stages;
    private final TeamRepo team;
    private final FormRepo forms;
    private final ApplicationRepo applications;
    private final CandidateRepo candidates;
    private final BankRepo bank;
    private final SkillRepo skills;
    private final WebhookRepo deliveries;
    private final SettingsRepo settingsRepo;
    private final DepartmentRepository departments;
    private final PositionRepository positions;
    private final EmployeeRepository employees;
    private final CareersSupport support;
    private final Access access;
    private final ScoreService scorer;
    private final Webhooks webhooks;
    private final InboxService inbox;
    private final AuditService audit;
    private final JdbcTemplate jdbc;

    JobService(JobRepo jobs, StageRepo stages, TeamRepo team, FormRepo forms, ApplicationRepo applications, CandidateRepo candidates,
               BankRepo bank, SkillRepo skills, WebhookRepo deliveries, SettingsRepo settingsRepo, DepartmentRepository departments,
               PositionRepository positions, EmployeeRepository employees, CareersSupport support, Access access,
               ScoreService scorer, Webhooks webhooks, InboxService inbox, AuditService audit, JdbcTemplate jdbc) {
        this.jobs = jobs;
        this.stages = stages;
        this.team = team;
        this.forms = forms;
        this.applications = applications;
        this.candidates = candidates;
        this.bank = bank;
        this.skills = skills;
        this.deliveries = deliveries;
        this.settingsRepo = settingsRepo;
        this.departments = departments;
        this.positions = positions;
        this.employees = employees;
        this.support = support;
        this.access = access;
        this.scorer = scorer;
        this.webhooks = webhooks;
        this.inbox = inbox;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    /** RULE: only published, public (or both) jobs whose deadline hasn't passed appear in the public API. */
    static boolean publiclyOpen(Job j, Instant now) {
        return j.status == JobStatus.PUBLISHED && j.visibility != Visibility.INTERNAL
                && (j.deadlineAt == null || j.deadlineAt.isAfter(now));
    }

    // ---------- Settings ----------

    @Transactional
    SettingsResponse settings() {
        Access.requireRecruiter();
        return settingsResponse(support.settings());
    }

    @Transactional
    SettingsResponse updateSettings(SettingsRequest r) {
        Access.requireRecruiter();
        Settings s = support.settings();
        if (r.approvalRequired() != null) {
            if (!CurrentUser.get().isAdmin()) throw ApiException.forbidden(); // only Org Admins can turn approval on or off
            s.approvalRequired = r.approvalRequired();
        }
        if (r.autoRejectKnockouts() != null) s.autoRejectKnockouts = r.autoRejectKnockouts();
        if (r.shortlistThreshold() != null) s.shortlistThreshold = r.shortlistThreshold();
        if (r.shortlistMultiplier() != null) s.shortlistMultiplier = r.shortlistMultiplier();
        if (r.applicationRetentionMonths() != null) s.applicationRetentionMonths = r.applicationRetentionMonths();
        if (r.talentPoolRetentionMonths() != null) s.talentPoolRetentionMonths = r.talentPoolRetentionMonths();
        if (r.regretDelayDays() != null) s.regretDelayDays = r.regretDelayDays();
        if (r.notifyManagerInternal() != null) s.notifyManagerInternal = r.notifyManagerInternal();
        if (r.defaultWeights() != null) s.defaultWeights = Json.write(checkWeights(r.defaultWeights()));
        if (r.stageTemplate() != null) s.stageTemplate = Json.write(checkStages(r.stageTemplate().stream()
                .map(t -> new StageDto(null, t.name(), t.kind(), t.candidateLabel(), t.emailTemplate())).toList()).stream()
                .map(d -> new StageTemplate(d.name(), d.kind(), d.candidateLabel(), d.emailTemplate())).toList());
        if (r.emailTemplates() != null) s.emailTemplates = Json.write(r.emailTemplates());
        if (r.scorecardCriteria() != null) {
            if (r.scorecardCriteria().isEmpty()) throw ApiException.badRequest("Keep at least one scorecard criterion");
            s.scorecardCriteria = Json.write(r.scorecardCriteria());
        }
        if (r.privacyNotice() != null) s.privacyNotice = r.privacyNotice();
        audit.record("recruitment.settings", "recruitment_settings", s.getId(), null);
        return settingsResponse(s);
    }

    private SettingsResponse settingsResponse(Settings s) {
        return new SettingsResponse(s.approvalRequired, s.autoRejectKnockouts, s.shortlistThreshold, s.shortlistMultiplier,
                s.applicationRetentionMonths, s.talentPoolRetentionMonths, s.regretDelayDays, s.notifyManagerInternal,
                Json.read(s.defaultWeights, Weights.class), support.stageTemplate(s), support.emailTemplates(s),
                CareersSupport.EMAIL_VARIABLES, support.scorecardCriteria(s), s.privacyNotice);
    }

    // ---------- Website integration ----------

    @Transactional
    IntegrationResponse integration() {
        Access.requireRecruiter();
        return integrationResponse(support.settings(), null);
    }

    @Transactional
    IntegrationResponse updateIntegration(IntegrationRequest r) {
        Access.requireRecruiter();
        Settings s = support.settings();
        if (r.publicSlug() != null) s.publicSlug = r.publicSlug();
        if (r.careersPageUrl() != null) s.careersPageUrl = blankToNull(r.careersPageUrl());
        if (r.jobDetailUrlPattern() != null) s.jobDetailUrlPattern = blankToNull(r.jobDetailUrlPattern());
        if (r.customApplyDomain() != null) s.customApplyDomain = blankToNull(r.customApplyDomain());
        if (r.webhookUrl() != null) s.webhookUrl = blankToNull(r.webhookUrl());
        Map<String, String> branding = new LinkedHashMap<>(branding(s));
        if (r.logoUrl() != null) branding.put("logo", r.logoUrl());
        if (r.brandColor() != null) branding.put("color", r.brandColor());
        s.branding = Json.write(branding);
        String shownSecret = null;
        if (Boolean.TRUE.equals(r.rotateWebhookSecret()) || (s.webhookUrl != null && s.webhookSecret == null)) {
            shownSecret = "whsec_" + CareersSupport.newToken();
            s.webhookSecret = shownSecret;
        }
        settingsRepo.saveAndFlush(s); // a taken public slug or domain fails here with 409
        audit.record("recruitment.website_integration", "recruitment_settings", s.getId(), null);
        return integrationResponse(s, shownSecret);
    }

    @Transactional
    TestWebhookResponse testWebhook() {
        Access.requireRecruiter();
        Settings s = support.settings();
        if (s.webhookUrl == null) throw ApiException.badRequest("Set a webhook URL first");
        String body = Json.write(Map.of("event", "job.updated", "orgSlug", s.publicSlug, "jobSlug", "test",
                "occurredAt", Instant.now().toString()));
        try {
            int code = webhooks.post(s.webhookUrl, s.webhookSecret, body);
            return new TestWebhookResponse(code >= 200 && code < 300, code, null);
        } catch (Exception e) {
            return new TestWebhookResponse(false, null, String.valueOf(e.getMessage()));
        }
    }

    private IntegrationResponse integrationResponse(Settings s, String shownSecret) {
        Map<String, String> b = branding(s);
        String apiBase = ServletUriComponentsBuilder.fromCurrentContextPath().path("/public/v1").toUriString();
        String dns = s.customApplyDomain == null ? null : "Add a CNAME record for " + s.customApplyDomain
                + " pointing to your staff portal host, then add https://" + s.customApplyDomain + " to the API's CORS_ORIGINS.";
        List<WebhookView> recent = deliveries.findTop20ByOrderByCreatedAtDesc().stream()
                .map(d -> new WebhookView(d.event, d.status, d.statusCode, d.attempt, d.lastError, d.createdAt, d.deliveredAt)).toList();
        return new IntegrationResponse(s.publicSlug, s.careersPageUrl, s.jobDetailUrlPattern, s.customApplyDomain, dns,
                s.webhookUrl, s.webhookSecret != null, shownSecret, b.get("logo"), b.get("color"), apiBase,
                apiBase + "/orgs/" + s.publicSlug + "/jobs", recent);
    }

    static Map<String, String> branding(Settings s) {
        return Json.read(s.branding, new TypeReference<Map<String, String>>() {
        });
    }

    // ---------- Question bank and skills dictionary ----------

    @Transactional(readOnly = true)
    List<BankQuestionResponse> bank() {
        Access.requireRecruiter();
        return bank.findAllByOrderByLabel().stream()
                .map(b -> new BankQuestionResponse(b.getId(), Json.read(b.definition, FormRules.Question.class))).toList();
    }

    @Transactional
    BankQuestionResponse saveBankQuestion(UUID id, BankQuestionRequest r) {
        Access.requireRecruiter();
        FormRules.Question q = FormRules.validate(new FormRules.Form(List.of(r.question())), List.of()).questions().getFirst();
        BankQuestion b = id == null ? new BankQuestion() : TenantEntity.owned(bank.findById(id), "Question");
        b.label = q.label();
        b.definition = Json.write(q);
        bank.save(b);
        return new BankQuestionResponse(b.getId(), q);
    }

    @Transactional
    void deleteBankQuestion(UUID id) {
        Access.requireRecruiter();
        bank.delete(TenantEntity.owned(bank.findById(id), "Question"));
    }

    @Transactional
    List<SkillResponse> skills() {
        Access.requireRecruiter();
        support.settings(); // seeds the dictionary on first use
        return skills.findAllByOrderByLabel().stream().map(JobService::skill).toList();
    }

    @Transactional
    SkillResponse saveSkill(UUID id, SkillRequest r) {
        Access.requireRecruiter();
        Skill k = id == null ? new Skill() : TenantEntity.owned(skills.findById(id), "Skill");
        k.canonical = r.canonical();
        k.label = r.label().trim();
        k.synonyms = r.synonyms() == null ? new String[0] : r.synonyms().stream().map(String::trim).distinct().toArray(String[]::new);
        skills.saveAndFlush(k);
        return skill(k);
    }

    @Transactional
    void deleteSkill(UUID id) {
        Access.requireRecruiter();
        skills.delete(TenantEntity.owned(skills.findById(id), "Skill"));
    }

    private static SkillResponse skill(Skill k) {
        return new SkillResponse(k.getId(), k.canonical, k.label, List.of(k.synonyms));
    }

    // ---------- Jobs ----------

    @Transactional(readOnly = true)
    List<JobResponse> list(JobStatus status, UUID departmentId, UUID hiringManagerId) {
        CurrentUser u = CurrentUser.get();
        Settings s = settingsRepo.current().orElse(null);
        Set<UUID> mine = u.employeeId() == null ? Set.of() : team.findByEmployeeId(u.employeeId()).stream()
                .map(m -> m.jobId).collect(Collectors.toSet());
        Map<UUID, Map<String, Long>> counts = stageCounts();
        return jobs.findAllByOrderByCreatedAtDesc().stream()
                .filter(j -> Access.recruiter(u) || u.isSelf(j.hiringManagerId) || mine.contains(j.getId()))
                .filter(j -> status == null || j.status == status)
                .filter(j -> departmentId == null || departmentId.equals(j.departmentId))
                .filter(j -> hiringManagerId == null || hiringManagerId.equals(j.hiringManagerId))
                .map(j -> response(j, s, counts.getOrDefault(j.getId(), Map.of()))).toList();
    }

    @Transactional
    JobResponse get(UUID id) {
        Job j = access.jobToView(id);
        return response(j, support.settings(), stageCounts().getOrDefault(j.getId(), Map.of()));
    }

    @Transactional
    JobResponse create(JobRequest r) {
        CurrentUser u = CurrentUser.get();
        boolean recruiter = Access.recruiter(u);
        if (!recruiter) {
            // A hiring manager may draft a job for their own department, with themselves as hiring manager.
            Employee me = u.has(Role.MANAGER) && u.employeeId() != null ? employees.findInOrg(u.employeeId()).orElse(null) : null;
            if (me == null || r.departmentId() == null || !r.departmentId().equals(me.getDepartmentId())) throw ApiException.forbidden();
        }
        if (r.title() == null || r.title().isBlank()) throw ApiException.badRequest("A job needs a title");
        Settings s = support.settings();
        Job j = new Job();
        j.title = r.title().trim();
        j.scoringWeights = s.defaultWeights;
        j.shortlistThreshold = s.shortlistThreshold;
        j.autoRejectKnockouts = s.autoRejectKnockouts;
        j.createdBy = u.userId();
        if (!recruiter) j.hiringManagerId = u.employeeId();
        apply(j, r, true);
        j.slug = uniqueSlug(r.slug() != null ? r.slug() : CareersSupport.slugify(j.title));
        j.referenceCode = r.referenceCode() != null ? r.referenceCode() : referenceCode(j);
        jobs.saveAndFlush(j);
        int pos = 0;
        for (StageTemplate t : support.stageTemplate(s)) {
            Stage st = new Stage();
            st.jobId = j.getId();
            st.name = t.name();
            st.position = pos++;
            st.kind = t.kind();
            st.candidateLabel = t.candidateLabel();
            st.emailTemplate = t.emailTemplate();
            stages.save(st);
        }
        saveForm(j, FormRules.defaultForm());
        audit.record("job.create", "job", j.getId(), j.referenceCode);
        return get(j.getId());
    }

    @Transactional
    JobResponse update(UUID id, JobRequest r) {
        Job j = access.jobToManage(id);
        if (r.slug() != null && !r.slug().equals(j.slug)) {
            if (j.status != JobStatus.DRAFT) throw ApiException.conflict("SLUG_LOCKED", "The link can only change while the job is a draft");
            if (jobs.existsBySlug(r.slug())) throw ApiException.conflict("DUPLICATE", "Another job uses this link");
            j.slug = r.slug();
        }
        if (r.referenceCode() != null) j.referenceCode = r.referenceCode();
        String before = j.requirements + j.scoringWeights;
        apply(j, r, false);
        if (r.hiringManagerId() != null && !Access.recruiter(CurrentUser.get())) throw ApiException.forbidden();
        boolean rescore = !before.equals(j.requirements + j.scoringWeights);
        if (rescore) {
            j.requirementsVersion++;
            refreshSkillsQuestion(j);
        }
        jobs.saveAndFlush(j);
        if (rescore) rescoreAll(j); // RULE: requirement changes re-score existing applications
        if (j.status == JobStatus.PUBLISHED) webhooks.jobEvent("job.updated", j);
        audit.record("job.update", "job", j.getId(), null);
        return get(j.getId());
    }

    private void apply(Job j, JobRequest r, boolean creating) {
        if (r.title() != null) j.title = r.title().trim();
        if (r.departmentId() != null) j.departmentId = TenantEntity.owned(departments.findById(r.departmentId()), "Department").getId();
        if (r.positionId() != null) j.positionId = TenantEntity.owned(positions.findById(r.positionId()), "Position").getId();
        if (r.hiringManagerId() != null) j.hiringManagerId = employees.findInOrg(r.hiringManagerId())
                .orElseThrow(() -> ApiException.notFound("Hiring manager")).getId();
        if (r.openings() != null) j.openings = r.openings();
        if (r.locations() != null) j.locations = Json.write(r.locations().stream().map(String::trim).toList());
        if (r.workplaceType() != null) j.workplaceType = r.workplaceType();
        if (r.employmentType() != null) j.employmentType = r.employmentType();
        if (r.contractMonths() != null) j.contractMonths = r.contractMonths();
        if (r.salaryMin() != null) j.salaryMin = r.salaryMin();
        if (r.salaryMax() != null) j.salaryMax = r.salaryMax();
        if (j.salaryMin != null && j.salaryMax != null && j.salaryMin.compareTo(j.salaryMax) > 0) {
            throw ApiException.badRequest("The salary minimum is above the maximum");
        }
        if (r.salaryCurrency() != null) j.salaryCurrency = r.salaryCurrency();
        if (r.salaryPeriod() != null) j.salaryPeriod = r.salaryPeriod();
        if (r.showSalary() != null) j.showSalary = r.showSalary();
        if (r.summary() != null) j.summary = r.summary().trim();
        if (r.descriptionHtml() != null) j.descriptionHtml = CareersSupport.sanitize(r.descriptionHtml());
        if (r.requirements() != null) j.requirements = Json.write(checkRequirements(r.requirements()));
        if (r.scoringWeights() != null) j.scoringWeights = Json.write(checkWeights(r.scoringWeights()));
        if (r.shortlistThreshold() != null) j.shortlistThreshold = r.shortlistThreshold();
        if (r.shortlistSize() != null) j.shortlistSize = r.shortlistSize();
        if (r.visibility() != null) j.visibility = r.visibility();
        if (r.deadlineAt() != null) j.deadlineAt = r.deadlineAt();
        if (r.autoClose() != null) j.autoClose = r.autoClose();
        if (r.targetStartDate() != null) j.targetStartDate = r.targetStartDate();
        if (r.autoRejectKnockouts() != null) j.autoRejectKnockouts = r.autoRejectKnockouts();
        if (r.blindReview() != null) j.blindReview = r.blindReview();
        if (creating && j.requirements == null) j.requirements = Json.write(Requirements.empty());
    }

    private Requirements checkRequirements(Requirements r) {
        Set<String> known = support.dictionary().keySet();
        for (String s : r.allSkills()) {
            if (!known.contains(s)) throw ApiException.unprocessable("UNKNOWN_SKILL", "Add \"" + s + "\" to the skills dictionary first");
        }
        if (r.minEducation() != null && MatchScorer.educationRank(r.minEducation()) < 0) {
            throw ApiException.badRequest("minEducation must be one of " + FormRules.EDUCATION_LEVELS);
        }
        return r;
    }

    static Weights checkWeights(Weights w) {
        if (w.requiredSkills() < 0 || w.experience() < 0 || w.screening() < 0 || w.education() < 0 || w.niceToHave() < 0
                || w.location() < 0 || w.total() != 100) {
            throw ApiException.unprocessable("WEIGHTS_INVALID", "Scoring weights must be 0 or more and total 100 (now " + w.total() + ")");
        }
        return w;
    }

    private String uniqueSlug(String base) {
        String slug = base;
        for (int i = 2; jobs.existsBySlug(slug); i++) slug = base + "-" + i;
        return slug;
    }

    /** e.g. TECH-2026-014: department code (else JOB), year, running number. */
    private String referenceCode(Job j) {
        String prefix = j.departmentId == null ? "JOB" : departments.findById(j.departmentId).map(Department::getCode)
                .filter(c -> c != null && !c.isBlank()).map(c -> c.toUpperCase().replaceAll("[^A-Z0-9]", "")).orElse("JOB");
        String head = prefix + "-" + LocalDate.now(ZoneId.of("Africa/Nairobi")).getYear() + "-";
        long n = jobs.countByReferenceCodeStartingWith(head) + 1;
        while (jobs.existsByReferenceCode(head + String.format("%03d", n))) n++;
        return head + String.format("%03d", n);
    }

    // ---------- Status changes ----------

    @Transactional
    JobResponse submitForApproval(UUID id) {
        Job j = access.jobToManage(id);
        if (!support.settings().approvalRequired) throw ApiException.conflict("APPROVAL_OFF", "Job approval is off: publish directly");
        requireStatus(j, JobStatus.DRAFT);
        j.status = JobStatus.PENDING_APPROVAL;
        inbox.notify(orgAdmins(j.getOrgId()), Event.RECRUITMENT, "Job waiting for approval: " + j.title, null,
                "/recruitment/jobs/" + j.getId());
        audit.record("job.submit_approval", "job", j.getId(), null);
        return get(id);
    }

    @Transactional
    JobResponse approve(UUID id) {
        if (!CurrentUser.get().isAdmin()) throw ApiException.forbidden();
        Job j = access.job(id);
        requireStatus(j, JobStatus.PENDING_APPROVAL);
        j.approvedBy = CurrentUser.get().userId();
        j.approvedAt = Instant.now();
        goLive(j);
        audit.record("job.approve", "job", j.getId(), null);
        return get(id);
    }

    @Transactional
    JobResponse publish(UUID id) {
        Job j = access.jobAsRecruiter(id);
        if (j.status == JobStatus.DRAFT && support.settings().approvalRequired && j.approvedAt == null) {
            throw ApiException.conflict("APPROVAL_REQUIRED", "An Org Admin must approve this job first");
        }
        requireStatus(j, JobStatus.DRAFT, JobStatus.PAUSED);
        goLive(j);
        audit.record("job.publish", "job", j.getId(), null);
        return get(id);
    }

    private void goLive(Job j) {
        if (j.deadlineAt != null && !j.deadlineAt.isAfter(Instant.now())) {
            throw ApiException.conflict("DEADLINE_PASSED", "Move the application deadline into the future first");
        }
        checkWeights(ScoreService.weights(j));
        j.status = JobStatus.PUBLISHED;
        if (j.publishedAt == null) j.publishedAt = Instant.now();
        j.closedAt = null;
        webhooks.jobEvent("job.published", j);
    }

    @Transactional
    JobResponse pause(UUID id) {
        Job j = access.jobAsRecruiter(id);
        requireStatus(j, JobStatus.PUBLISHED);
        j.status = JobStatus.PAUSED;
        webhooks.jobEvent("job.paused", j);
        audit.record("job.pause", "job", j.getId(), null);
        return get(id);
    }

    @Transactional
    JobResponse close(UUID id) {
        Job j = access.jobAsRecruiter(id);
        requireStatus(j, JobStatus.PUBLISHED, JobStatus.PAUSED, JobStatus.PENDING_APPROVAL, JobStatus.DRAFT);
        closeJob(j);
        audit.record("job.close", "job", j.getId(), null);
        return get(id);
    }

    /** Also used by the auto-close job at the deadline. */
    void closeJob(Job j) {
        boolean wasLive = j.status == JobStatus.PUBLISHED || j.status == JobStatus.PAUSED;
        j.status = JobStatus.CLOSED;
        j.closedAt = Instant.now();
        if (wasLive) webhooks.jobEvent("job.closed", j);
    }

    @Transactional
    JobResponse reopen(UUID id) {
        Job j = access.jobAsRecruiter(id);
        requireStatus(j, JobStatus.CLOSED);
        goLive(j);
        audit.record("job.reopen", "job", j.getId(), null);
        return get(id);
    }

    @Transactional
    JobResponse archive(UUID id) {
        Job j = access.jobAsRecruiter(id);
        requireStatus(j, JobStatus.CLOSED);
        j.status = JobStatus.ARCHIVED;
        audit.record("job.archive", "job", j.getId(), null);
        return get(id);
    }

    /** A new draft with the same fields, form, stages and team, for roles hired repeatedly. */
    @Transactional
    JobResponse duplicate(UUID id) {
        Job src = access.jobAsRecruiter(id);
        Job j = new Job();
        j.title = src.title;
        j.departmentId = src.departmentId;
        j.positionId = src.positionId;
        j.hiringManagerId = src.hiringManagerId;
        j.openings = src.openings;
        j.locations = src.locations;
        j.workplaceType = src.workplaceType;
        j.employmentType = src.employmentType;
        j.contractMonths = src.contractMonths;
        j.salaryMin = src.salaryMin;
        j.salaryMax = src.salaryMax;
        j.salaryCurrency = src.salaryCurrency;
        j.salaryPeriod = src.salaryPeriod;
        j.showSalary = src.showSalary;
        j.summary = src.summary;
        j.descriptionHtml = src.descriptionHtml;
        j.requirements = src.requirements;
        j.scoringWeights = src.scoringWeights;
        j.shortlistThreshold = src.shortlistThreshold;
        j.shortlistSize = src.shortlistSize;
        j.visibility = src.visibility;
        j.autoClose = src.autoClose;
        j.autoRejectKnockouts = src.autoRejectKnockouts;
        j.blindReview = src.blindReview;
        j.createdBy = CurrentUser.get().userId();
        j.slug = uniqueSlug(src.slug.replaceAll("-\\d+$", ""));
        j.referenceCode = referenceCode(j);
        jobs.saveAndFlush(j);
        for (Stage s : stages.findByJobIdOrderByPosition(src.getId())) {
            Stage c = new Stage();
            c.jobId = j.getId();
            c.name = s.name;
            c.position = s.position;
            c.kind = s.kind;
            c.candidateLabel = s.candidateLabel;
            c.emailTemplate = s.emailTemplate;
            stages.save(c);
        }
        for (TeamMember m : team.findByJobId(src.getId())) {
            TeamMember c = new TeamMember();
            c.jobId = j.getId();
            c.employeeId = m.employeeId;
            c.role = m.role;
            team.save(c);
        }
        FormRules.Form form = scorer.latestForm(src);
        saveForm(j, new FormRules.Form(form.visible()));
        audit.record("job.duplicate", "job", j.getId(), src.referenceCode);
        return get(j.getId());
    }

    private static void requireStatus(Job j, JobStatus... allowed) {
        for (JobStatus s : allowed) if (j.status == s) return;
        throw ApiException.conflict("INVALID_STATUS", "Not possible while the job is " + j.status.name().toLowerCase().replace('_', ' '));
    }

    // ---------- Form, stages, team ----------

    @Transactional(readOnly = true)
    FormResponse form(UUID id) {
        Job j = access.jobToView(id);
        return new FormResponse(scorer.latestVersion(j), scorer.latestForm(j), applications.existsByJobId(j.getId()));
    }

    @Transactional
    FormResponse saveForm(UUID id, FormRules.Form form) {
        Job j = access.jobToManage(id);
        saveForm(j, form);
        audit.record("job.form", "job", j.getId(), null);
        return form(id);
    }

    /** Validates and stores a new version. RULE: with applications, questions can only be hidden. */
    private void saveForm(Job j, FormRules.Form form) {
        FormRules.Form clean = FormRules.validate(form, ScoreService.requirements(j).allSkills());
        JobForm prev = scorer.latest(j);
        if (prev != null && applications.existsByJobId(j.getId())) {
            FormRules.checkEvolution(Json.read(prev.definition, FormRules.Form.class), clean);
        }
        JobForm f = new JobForm();
        f.jobId = j.getId();
        f.version = prev == null ? 1 : prev.version + 1;
        f.definition = Json.write(clean);
        forms.save(f);
    }

    /** Keeps the skills checklist in step with the job's skills. */
    private void refreshSkillsQuestion(Job j) {
        JobForm prev = scorer.latest(j);
        if (prev == null) return;
        FormRules.Form current = Json.read(prev.definition, FormRules.Form.class);
        if (current.questions().stream().noneMatch(q -> q.type() == FormRules.Type.SKILLS)) return;
        saveForm(j, current);
    }

    @Transactional(readOnly = true)
    List<StageDto> stages(UUID id) {
        Job j = access.jobToView(id);
        return stages.findByJobIdOrderByPosition(j.getId()).stream()
                .map(s -> new StageDto(s.getId(), s.name, s.kind, s.candidateLabel, s.emailTemplate)).toList();
    }

    /** Replaces the job's stages in the given order. Stages with applications can't be removed. */
    @Transactional
    List<StageDto> saveStages(UUID id, List<StageDto> wanted) {
        Job j = access.jobAsRecruiter(id);
        checkStages(wanted);
        Map<UUID, Stage> existing = stages.findByJobIdOrderByPosition(j.getId()).stream()
                .collect(Collectors.toMap(Stage::getId, s -> s));
        Set<UUID> kept = wanted.stream().map(StageDto::id).filter(Objects::nonNull).collect(Collectors.toSet());
        for (Stage s : existing.values()) {
            if (!kept.contains(s.getId())) {
                Integer used = jdbc.queryForObject("select count(*) from applications where stage_id = ?", Integer.class, s.getId());
                Integer moved = jdbc.queryForObject("select count(*) from application_stage_history where to_stage_id = ? or from_stage_id = ?",
                        Integer.class, s.getId(), s.getId());
                if ((used != null && used > 0) || (moved != null && moved > 0)) {
                    throw ApiException.conflict("STAGE_IN_USE", "\"" + s.name + "\" has applications; keep it or rename it");
                }
                stages.delete(s);
            }
        }
        int pos = 0;
        for (StageDto d : wanted) {
            Stage s = d.id() == null ? new Stage() : existing.get(d.id());
            if (s == null) throw ApiException.notFound("Stage");
            s.jobId = j.getId();
            s.name = d.name().trim();
            s.position = pos++;
            s.kind = d.kind();
            s.candidateLabel = d.candidateLabel().trim();
            s.emailTemplate = d.emailTemplate();
            stages.save(s);
        }
        audit.record("job.stages", "job", j.getId(), null);
        return stages(id);
    }

    /** First stage is ACTIVE; exactly one HIRED, REJECTED and WITHDRAWN stage. */
    static List<StageDto> checkStages(List<StageDto> list) {
        if (list.isEmpty() || list.getFirst().kind() != StageKind.ACTIVE) {
            throw ApiException.unprocessable("STAGES_INVALID", "The first stage must be an active one (like Applied)");
        }
        for (StageKind k : List.of(StageKind.HIRED, StageKind.REJECTED, StageKind.WITHDRAWN)) {
            if (list.stream().filter(s -> s.kind() == k).count() != 1) {
                throw ApiException.unprocessable("STAGES_INVALID", "Keep exactly one " + k.name().toLowerCase() + " stage");
            }
        }
        return list;
    }

    @Transactional(readOnly = true)
    List<TeamMemberDto> team(UUID id) {
        Job j = access.jobToView(id);
        List<TeamMember> members = team.findByJobId(j.getId());
        Map<UUID, String> names = names(members.stream().map(m -> m.employeeId).toList());
        return members.stream().map(m -> new TeamMemberDto(m.employeeId, m.role, names.get(m.employeeId))).toList();
    }

    @Transactional
    List<TeamMemberDto> saveTeam(UUID id, List<TeamMemberDto> members) {
        Job j = access.jobAsRecruiter(id);
        Map<UUID, String> names = names(members.stream().map(TeamMemberDto::employeeId).toList());
        for (TeamMemberDto m : members) if (!names.containsKey(m.employeeId())) throw ApiException.notFound("Employee");
        team.deleteByJobId(j.getId());
        team.flush();
        for (TeamMemberDto m : members.stream().collect(Collectors.toMap(TeamMemberDto::employeeId, m -> m, (a, b) -> b)).values()) {
            TeamMember t = new TeamMember();
            t.jobId = j.getId();
            t.employeeId = m.employeeId();
            t.role = m.role();
            team.save(t);
        }
        audit.record("job.team", "job", j.getId(), null);
        return team(id);
    }

    Map<UUID, String> names(List<UUID> ids) {
        return employees.findByIdIn(ids).stream().collect(Collectors.toMap(Employee::getId, Employee::displayName));
    }

    // ---------- Scores and stats ----------

    @Transactional
    RescoreResponse rescore(UUID id) {
        Job j = access.jobAsRecruiter(id);
        return new RescoreResponse(rescoreAll(j), MatchScorer.ALGORITHM + "." + j.requirementsVersion);
    }

    // ponytail: re-scores inside the request; fine for hundreds of applications. Move to a background job with progress if a
    // job ever gets thousands.
    int rescoreAll(Job j) {
        Map<String, List<String>> dict = support.dictionary();
        List<Application> apps = applications.findByJobIdOrderBySubmittedAtDesc(j.getId());
        for (Application a : apps) {
            if (a.anonymizedAt != null) continue;
            String location = candidates.findById(a.candidateId).map(c -> c.location).orElse(null);
            scorer.score(a, j, location, dict);
        }
        return apps.size();
    }

    @Transactional(readOnly = true)
    JobStats stats(UUID id) {
        Job j = access.jobToView(id);
        List<Application> apps = applications.findByJobIdOrderBySubmittedAtDesc(j.getId());
        Map<UUID, String> stageNames = stages.findByJobIdOrderByPosition(j.getId()).stream().collect(Collectors.toMap(Stage::getId, s -> s.name));
        Instant dayStart = LocalDate.now(ZoneId.of("Africa/Nairobi")).atStartOfDay(ZoneId.of("Africa/Nairobi")).toInstant();
        return new JobStats(apps.size(), apps.stream().filter(a -> a.submittedAt.isAfter(dayStart)).count(),
                count(apps, a -> stageNames.getOrDefault(a.stageId, "?")),
                count(apps.stream().filter(a -> "ELIGIBLE".equals(a.eligibility)).toList(), a -> a.matchBucket == null ? "UNSCORED" : a.matchBucket),
                count(apps, a -> a.eligibility), count(apps, a -> a.source));
    }

    private static Map<String, Long> count(List<Application> apps, java.util.function.Function<Application, String> key) {
        return apps.stream().collect(Collectors.groupingBy(key, LinkedHashMap::new, Collectors.counting()));
    }

    @Transactional(readOnly = true)
    HomeSummary home() {
        Access.requireRecruiter();
        Map<UUID, Map<String, Long>> counts = stageCounts();
        List<HomeJob> open = jobs.findByStatusOrderByPublishedAtDesc(JobStatus.PUBLISHED).stream()
                .map(j -> new HomeJob(j.getId(), j.title, j.status, j.deadlineAt, counts.getOrDefault(j.getId(), Map.of()))).toList();
        ZoneId zone = ZoneId.of("Africa/Nairobi");
        Instant dayStart = LocalDate.now(zone).atStartOfDay(zone).toInstant();
        UUID org = CurrentUser.get().orgId();
        Long today = jdbc.queryForObject("select count(*) from applications where organization_id = ? and submitted_at >= ?",
                Long.class, org, java.sql.Timestamp.from(dayStart));
        Instant weekStart = LocalDate.now(zone).with(java.time.DayOfWeek.MONDAY).atStartOfDay(zone).toInstant();
        Long interviews = jdbc.queryForObject("select count(*) from interviews where organization_id = ? and status = 'SCHEDULED'"
                + " and starts_at >= ? and starts_at < ?", Long.class, org, java.sql.Timestamp.from(weekStart),
                java.sql.Timestamp.from(weekStart.plusSeconds(7 * 86400)));
        Long offers = jdbc.queryForObject("select count(*) from offers where organization_id = ? and status in ('DRAFT','APPROVED','SENT')",
                Long.class, org);
        return new HomeSummary(open, today == null ? 0 : today, interviews == null ? 0 : interviews, offers == null ? 0 : offers);
    }

    /** job id -> stage name -> applications, for this org. */
    private Map<UUID, Map<String, Long>> stageCounts() {
        Map<UUID, Map<String, Long>> out = new HashMap<>();
        jdbc.query("""
                select a.job_id, s.name, count(*) as n from applications a join job_stages s on s.id = a.stage_id
                 where a.organization_id = ? group by a.job_id, s.name, s.position order by s.position""",
                rs -> {
                    out.computeIfAbsent(rs.getObject(1, UUID.class), k -> new LinkedHashMap<>()).put(rs.getString(2), rs.getLong(3));
                }, CurrentUser.get().orgId());
        return out;
    }

    private JobResponse response(Job j, Settings s, Map<String, Long> counts) {
        CurrentUser u = CurrentUser.get();
        Access.Level level = access.level(j);
        boolean recruiterHere = level == Access.Level.RECRUITER;
        String dept = j.departmentId == null ? null : departments.findById(j.departmentId).map(Department::getName).orElse(null);
        return new JobResponse(j.getId(), j.slug, j.referenceCode, j.title, j.departmentId, dept, j.positionId, j.hiringManagerId,
                j.openings, j.filledCount, Json.read(j.locations, new TypeReference<List<String>>() {
                }), j.workplaceType, j.employmentType, j.contractMonths, j.salaryMin, j.salaryMax, j.salaryCurrency, j.salaryPeriod,
                j.showSalary, j.summary, j.descriptionHtml, ScoreService.requirements(j), ScoreService.weights(j), j.shortlistThreshold,
                j.shortlistSize, j.visibility, j.status, j.publishedAt, j.deadlineAt, j.autoClose, j.targetStartDate,
                j.autoRejectKnockouts, j.blindReview, j.approvedAt, j.closedAt, j.createdAt,
                s == null ? null : support.applyUrl(s, j, null), counts,
                new JobPermissions(recruiterHere || (j.status == JobStatus.DRAFT && u.isSelf(j.hiringManagerId)), recruiterHere,
                        u.isAdmin() && j.status == JobStatus.PENDING_APPROVAL, level.compareTo(Access.Level.HIRING_MANAGER) >= 0));
    }

    private List<UUID> orgAdmins(UUID orgId) {
        return jdbc.queryForList("select employee_id from memberships where organization_id = ? and active and employee_id is not null"
                + " and roles @> array['ORG_ADMIN']::text[]", UUID.class, orgId);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
