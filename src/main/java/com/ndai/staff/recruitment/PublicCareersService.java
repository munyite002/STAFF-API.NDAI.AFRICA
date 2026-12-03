package com.ndai.staff.recruitment;

import com.ndai.staff.audit.AuditService;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.Json;
import com.ndai.staff.common.PhoneNumbers;
import com.ndai.staff.files.FileService;
import com.ndai.staff.files.StoredFile;
import com.ndai.staff.inbox.InboxService;
import com.ndai.staff.inbox.InboxService.NewTask;
import com.ndai.staff.inbox.TaskType;
import com.ndai.staff.org.Department;
import com.ndai.staff.org.OrgRepositories.DepartmentRepository;
import com.ndai.staff.org.OrganizationRepository;
import com.ndai.staff.recruitment.RecruitmentDtos.*;
import com.ndai.staff.recruitment.RecruitmentRecords.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.core.type.TypeReference;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * The no-login side (spec 6.2): job lists and feeds for the website, the apply form, uploads, submit, and the candidate's
 * status, withdraw, delete-request and offer pages. Never returns employee ids, notes, scores or salary expectations.
 * <p>
 * Requests have no signed-in user, so the org is found first (slug, host or token hash, unfiltered), then the work runs
 * inside that org with its own transaction.
 */
@Service
class PublicCareersService {

    static final long MAX_FILE_BYTES = 5L * 1024 * 1024;
    static final int MAX_OTHER_FILES = 5;
    static final Duration UPLOAD_TTL = Duration.ofHours(2);
    static final Set<String> CV_TYPES = Set.of(FileService.PDF, FileService.DOCX);
    static final Set<String> OTHER_TYPES = Set.of(FileService.PDF, FileService.JPEG, FileService.PNG);
    private static final Set<String> SOURCES = Set.of("website", "direct", "referral", "linkedin", "talent_pool", "job_board", "other");

    private final SettingsRepo settingsRepo;
    private final JobRepo jobs;
    private final StageRepo stages;
    private final CandidateRepo candidates;
    private final ApplicationRepo applications;
    private final AppFileRepo appFiles;
    private final UploadRepo uploads;
    private final ReferralRepo referrals;
    private final InterviewRepo interviews;
    private final OfferRepo offers;
    private final DepartmentRepository departments;
    private final OrganizationRepository orgs;
    private final FileService files;
    private final CareersSupport support;
    private final ScoreService scorer;
    private final ApplicationService applicationService;
    private final PublicGuards guards;
    private final InboxService inbox;
    private final AuditService audit;
    private final TransactionTemplate tx;

    PublicCareersService(SettingsRepo settingsRepo, JobRepo jobs, StageRepo stages, CandidateRepo candidates, ApplicationRepo applications,
                         AppFileRepo appFiles, UploadRepo uploads, ReferralRepo referrals, InterviewRepo interviews, OfferRepo offers,
                         DepartmentRepository departments, OrganizationRepository orgs, FileService files, CareersSupport support,
                         ScoreService scorer, ApplicationService applicationService, PublicGuards guards, InboxService inbox,
                         AuditService audit, TransactionTemplate tx) {
        this.settingsRepo = settingsRepo;
        this.jobs = jobs;
        this.stages = stages;
        this.candidates = candidates;
        this.applications = applications;
        this.appFiles = appFiles;
        this.uploads = uploads;
        this.referrals = referrals;
        this.interviews = interviews;
        this.offers = offers;
        this.departments = departments;
        this.orgs = orgs;
        this.files = files;
        this.support = support;
        this.scorer = scorer;
        this.applicationService = applicationService;
        this.guards = guards;
        this.inbox = inbox;
        this.audit = audit;
        this.tx = tx;
    }

    // ---------- Org and jobs (any origin, cached 60 s) ----------

    PublicOrg org(String orgSlug, String ip) {
        guards.read(ip);
        return inOrg(orgSlug, s -> {
            Map<String, String> b = JobService.branding(s);
            return new PublicOrg(orgs.require(s.getOrgId()).getName(), s.publicSlug, b.get("logo"), b.get("color"),
                    support.careersPageUrl(s), s.privacyNotice);
        });
    }

    PublicList jobs(String orgSlug, String department, String location, String type, String workplace, String q, int page,
                    int pageSize, String ip) {
        guards.read(ip);
        int size = Math.clamp(pageSize, 1, 50);
        int p = Math.max(1, page);
        return inOrg(orgSlug, s -> {
            List<PublicJob> all = openJobs(s).stream()
                    .filter(j -> department == null || department.equalsIgnoreCase(j.department()))
                    .filter(j -> location == null || j.locations().stream().anyMatch(l -> l.equalsIgnoreCase(location)))
                    .filter(j -> type == null || type.equalsIgnoreCase(j.employmentType()))
                    .filter(j -> workplace == null || workplace.equalsIgnoreCase(j.workplaceType()))
                    .filter(j -> q == null || q.isBlank() || contains(j.title(), q) || contains(j.summary(), q))
                    .toList();
            List<PublicJob> slice = all.stream().skip((long) (p - 1) * size).limit(size).toList();
            return new PublicList(slice, new PublicMeta(p, size, all.size()));
        });
    }

    /** Feeds for job boards: every open public job, no paging. */
    PublicList feed(String orgSlug, String ip) {
        guards.read(ip);
        return inOrg(orgSlug, s -> {
            List<PublicJob> all = openJobs(s);
            return new PublicList(all, new PublicMeta(1, all.size(), all.size()));
        });
    }

    String rss(String orgSlug, String ip) {
        guards.read(ip);
        return inOrg(orgSlug, s -> {
            String orgName = orgs.require(s.getOrgId()).getName();
            StringBuilder x = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<rss version=\"2.0\"><channel>");
            x.append("<title>").append(xml("Jobs at " + orgName)).append("</title>");
            x.append("<link>").append(xml(support.careersPageUrl(s))).append("</link>");
            x.append("<description>").append(xml("Open roles at " + orgName)).append("</description>");
            for (PublicJob j : openJobs(s)) {
                x.append("<item><title>").append(xml(j.title())).append("</title>")
                        .append("<link>").append(xml(j.detailUrl())).append("</link>")
                        .append("<guid isPermaLink=\"false\">").append(xml(orgName + ":" + j.slug())).append("</guid>")
                        .append("<pubDate>").append(DateTimeFormatter.RFC_1123_DATE_TIME.format(j.postedAt().atOffset(ZoneOffset.UTC)))
                        .append("</pubDate>")
                        .append("<description>").append(xml(j.summary() == null ? "" : j.summary())).append("</description></item>");
            }
            return x.append("</channel></rss>").toString();
        });
    }

    /** 200 with the job, 410 with {status, title, otherJobsUrl} once it closed or paused, 404 for anything else. */
    ResponseEntity<Object> job(String orgSlug, String jobSlug, String ip) {
        guards.read(ip);
        return inOrg(orgSlug, s -> {
            Job j = jobs.findBySlug(jobSlug).filter(x -> x.visibility != Visibility.INTERNAL)
                    .orElseThrow(() -> ApiException.notFound("Job"));
            if (JobService.publiclyOpen(j, Instant.now())) {
                return ResponseEntity.ok(new PublicOne(detail(s, j)));
            }
            boolean wasPublic = j.publishedAt != null && Set.of(JobStatus.PUBLISHED, JobStatus.PAUSED, JobStatus.CLOSED).contains(j.status);
            if (!wasPublic) throw ApiException.notFound("Job");
            String status = j.status == JobStatus.PAUSED ? "PAUSED" : "CLOSED";
            return ResponseEntity.status(HttpStatus.GONE).body(new PublicGone(status, j.title, support.careersPageUrl(s)));
        });
    }

    PublicForm form(String orgSlug, String jobSlug, String ip) {
        guards.read(ip);
        return inOrg(orgSlug, s -> {
            Job j = openJob(jobSlug);
            return new PublicForm(scorer.latestVersion(j), orgs.require(s.getOrgId()).getName(), j.title, j.summary,
                    new CoreFields(List.of("firstName", "lastName", "email", "phone", "location", "cv", "consent"),
                            List.of("pdf", "docx"), List.of("pdf", "jpg", "png"), (int) (MAX_FILE_BYTES / 1024 / 1024), MAX_OTHER_FILES),
                    scorer.latestForm(j).visible(), s.privacyNotice, guards.captchaRequired());
        });
    }

    // ---------- Upload and submit (apply domain only) ----------

    /** One file before submit: size, type, captcha and virus scan; usable for 2 hours. */
    UploadResponse upload(String orgSlug, String jobSlug, MultipartFile file, String kind, String captchaToken, String ip) {
        guards.upload(ip);
        if (file == null || file.isEmpty()) throw ApiException.badRequest("Choose a file to upload");
        if (file.getSize() > MAX_FILE_BYTES) {
            throw new ApiException(HttpStatus.CONTENT_TOO_LARGE, "FILE_TOO_LARGE", "Files can be at most 5 MB");
        }
        boolean cv = "cv".equalsIgnoreCase(kind);
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw ApiException.badRequest("We couldn't read that file. Try again.");
        }
        Settings s = settings(orgSlug);
        guards.captcha(captchaToken, ip);
        String mime = FileService.sniff(bytes);
        if (mime == null || !(cv ? CV_TYPES : OTHER_TYPES).contains(mime)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "UNSUPPORTED_FILE_TYPE",
                    cv ? "Upload your CV as a PDF or Word (.docx) file" : "Upload a PDF, JPG or PNG file");
        }
        guards.scan(bytes);
        return run(s.getOrgId(), () -> {
            Job j = openJob(jobSlug);
            StoredFile f = files.store(bytes, file.getOriginalFilename(), cv ? CV_TYPES : OTHER_TYPES);
            Upload u = new Upload();
            u.jobId = j.getId();
            u.fileId = f.getId();
            u.kind = cv ? "cv" : "other";
            u.expiresAt = Instant.now().plus(UPLOAD_TTL);
            uploads.save(u);
            return new UploadResponse(u.getId(), f.getFilename(), f.getSize(), u.expiresAt);
        });
    }

    SubmitResponse submit(String orgSlug, String jobSlug, SubmitRequest r, String ip, String userAgent) {
        if (r.website() != null && !r.website().isBlank()) {
            // Honeypot filled in: a bot. Look successful, store nothing.
            return new SubmitResponse("APP-" + CareersSupport.suffix());
        }
        Settings s = settings(orgSlug);
        guards.submit(ip, s.getOrgId().toString(), r.email());
        guards.captcha(r.captchaToken(), ip);
        String phone = phone(r.phone());
        String token = CareersSupport.newToken();
        try {
            return run(s.getOrgId(), () -> {
                Job j = openJob(jobSlug);
                Settings settings = support.settings();

                // Files: the CV plus up to 5 others, all uploaded to this job, unused and unexpired.
                Upload cvUpload = upload(r.cvUploadId(), j, "cv");
                List<FileRef> refs = r.files() == null ? List.of() : r.files();
                List<Upload> others = refs.stream().map(f -> upload(f.uploadId(), j, "other")).toList();

                Map<String, Object> raw = new LinkedHashMap<>(r.answers() == null ? Map.of() : r.answers());
                refs.stream().filter(f -> f.questionKey() != null).forEach(f -> raw.put(f.questionKey(), f.uploadId().toString()));
                FormRules.Form form = scorer.latestForm(j);
                Map<String, Object> answers = FormRules.clean(form, raw);

                Candidate c = candidates.findByEmail(r.email().trim()).orElseGet(() -> {
                    Candidate n = new Candidate();
                    n.email = r.email().trim().toLowerCase(Locale.ROOT);
                    n.sourceFirst = source(r.src(), r.ref());
                    return n;
                });
                if (c.getId() != null && applications.findByJobIdAndCandidateId(j.getId(), c.getId()).isPresent()) {
                    throw alreadyApplied();
                }
                c.firstName = r.firstName().trim();
                c.lastName = r.lastName().trim();
                c.phone = phone;
                c.location = r.location().trim();
                if (answers.get("linkedinUrl") instanceof String url) c.linkedinUrl = url;
                if (answers.get("yearsExperience") != null) c.yearsExperience = BigDecimal.valueOf(FormRules.number(answers.get("yearsExperience")));
                if (r.talentPool()) {
                    c.talentPoolConsent = true;
                    c.consentAt = Instant.now();
                    c.retentionUntil = Instant.now().plus(Duration.ofDays(30L * settings.talentPoolRetentionMonths));
                }
                candidates.saveAndFlush(c);

                Application a = applicationService.newApplication(j, c, scorer.latestVersion(j), answers, source(r.src(), r.ref()));
                a.statusTokenHash = CareersSupport.hash(token);
                a.utm = r.utm() == null || r.utm().isEmpty() ? null : Json.write(r.utm());
                a.ip = ip;
                a.userAgent = userAgent == null ? null : userAgent.substring(0, Math.min(500, userAgent.length()));
                if (r.ref() != null && !r.ref().isBlank()) {
                    referrals.findByCode(r.ref().trim()).ifPresent(code -> a.referrerEmployeeId = code.employeeId);
                }
                attachCv(a, cvUpload);
                applications.saveAndFlush(a);
                attach(a, cvUpload, "cv", null);
                for (int i = 0; i < others.size(); i++) {
                    Upload u = others.get(i);
                    attach(a, u, "other", refs.get(i).questionKey());
                }
                scorer.score(a, j, c.location, support.dictionary());
                List<String> found = ScoreService.foundSkills(a);
                if (!found.isEmpty()) c.skills = java.util.stream.Stream.concat(List.of(c.skills).stream(), found.stream()).distinct().toArray(String[]::new);

                support.email(settings, "ACKNOWLEDGEMENT", a, c, j.title, Map.of("statusLink", support.statusLink(token)), null);
                support.tellTeam(j, "New application for " + j.title + " (" + a.referenceNo + ")", "/recruitment/applications/" + a.getId());
                audit.record("application.submit", "application", a.getId(), j.referenceCode);
                return new SubmitResponse(a.referenceNo);
            });
        } catch (DataIntegrityViolationException e) {
            // Two submits racing past the check: the unique (job, candidate) index decides.
            throw alreadyApplied();
        }
    }

    private static ApiException alreadyApplied() {
        return ApiException.conflict("ALREADY_APPLIED",
                "You've already applied for this job. To send a newer CV, use the status link in your confirmation email.");
    }

    // ---------- Candidate status page (status token) ----------

    StatusResponse status(String token, String ip) {
        guards.token(ip);
        Application found = byStatusToken(token);
        return run(found.getOrgId(), () -> {
            Application a = applications.findInOrg(found.getId()).orElseThrow();
            return statusOf(a);
        });
    }

    StatusResponse withdraw(String token, String ip) {
        guards.token(ip);
        Application found = byStatusToken(token);
        return run(found.getOrgId(), () -> {
            Application a = applications.findInOrg(found.getId()).orElseThrow();
            Job j = jobs.findInOrg(a.jobId).orElseThrow();
            Stage current = stages.findById(a.stageId).orElseThrow();
            if (!open(current)) throw ApiException.conflict("CLOSED", "This application is already closed");
            applicationService.moveTo(a, j, applicationService.stageOfKind(j, StageKind.WITHDRAWN), "Withdrawn by the candidate", null,
                    RecruitmentDtos.SendEmail.NO);
            support.tellTeam(j, "Application " + a.referenceNo + " for " + j.title + " was withdrawn", "/recruitment/applications/" + a.getId());
            return statusOf(a);
        });
    }

    /** Creates an HR task due in 30 days; completing it (anonymize) removes the data. */
    StatusResponse deleteRequest(String token, String ip) {
        guards.token(ip);
        Application found = byStatusToken(token);
        return run(found.getOrgId(), () -> {
            Application a = applications.findInOrg(found.getId()).orElseThrow();
            if (a.deleteRequestedAt == null) {
                a.deleteRequestedAt = Instant.now();
                Candidate c = candidates.findById(a.candidateId).orElseThrow();
                if (!inbox.hasOpenTask("candidate", c.getId())) {
                    inbox.task(NewTask.forRole("HR", TaskType.FOLLOWUP, "Delete applicant data: " + c.name() + " (" + a.referenceNo + ")",
                                    "/recruitment/candidates/" + c.getId(), "candidate", c.getId(), null)
                            .detail("The applicant asked us to delete their data. Use \"Anonymize\" on their profile within 30 days.")
                            .due(LocalDate.now(ApplicationService.NAIROBI).plusDays(30)));
                }
                audit.record("candidate.delete_request", "candidate", c.getId(), a.referenceNo);
            }
            return statusOf(a);
        });
    }

    /** A newer CV while the application is still in the first stage. Rescored with the new text. */
    StatusResponse updateCv(CvUpdateRequest r, String ip) {
        guards.token(ip);
        Application found = byStatusToken(r.token());
        return run(found.getOrgId(), () -> {
            Application a = applications.findInOrg(found.getId()).orElseThrow();
            Job j = jobs.findInOrg(a.jobId).orElseThrow();
            if (!canUpdateCv(a)) throw ApiException.conflict("CV_LOCKED", "Your application is already being reviewed, so the CV can't change now");
            Upload u = upload(r.uploadId(), j, "cv");
            UUID old = a.cvFileId;
            appFiles.findByApplicationId(a.getId()).stream().filter(f -> "cv".equals(f.kind)).forEach(appFiles::delete);
            attachCv(a, u);
            attach(a, u, "cv", null);
            appFiles.flush();
            applications.saveAndFlush(a);
            if (old != null) {
                try {
                    files.delete(files.require(old));
                } catch (RuntimeException ignored) {
                    // still referenced elsewhere; keep it
                }
            }
            Candidate c = candidates.findById(a.candidateId).orElseThrow();
            scorer.score(a, j, c.location, support.dictionary());
            audit.record("application.cv_update", "application", a.getId(), null);
            return statusOf(a);
        });
    }

    /**
     * The candidate's calendar file, linked from the invite email. The random interview id is the key; the file holds only
     * the time, place and job title.
     */
    ResponseEntity<byte[]> interviewIcs(UUID interviewId, String ip) {
        guards.token(ip);
        Interview root = interviews.findById(interviewId).orElseThrow(() -> ApiException.notFound("Interview"));
        return run(root.getOrgId(), () -> {
            Interview i = interviews.findById(interviewId).orElseThrow();
            Application found = applications.findInOrg(i.applicationId).orElseThrow();
            Job j = jobs.findInOrg(found.jobId).orElseThrow();
            return CareersSupport.icsResponse(CareersSupport.ics(i, j.title + " interview (" + i.round + ")",
                    orgs.require(found.getOrgId()).getName()));
        });
    }

    // ---------- Offers (offer token) ----------

    OfferView offer(String token, String ip) {
        guards.token(ip);
        Offer found = byOfferToken(token);
        return run(found.getOrgId(), () -> offerView(offers.findById(found.getId()).orElseThrow()));
    }

    ResponseEntity<byte[]> offerLetter(String token, String ip) {
        guards.token(ip);
        Offer found = byOfferToken(token);
        return run(found.getOrgId(), () -> {
            Offer o = offers.findById(found.getId()).orElseThrow();
            if (o.letterFileId == null) throw ApiException.notFound("Offer letter");
            return files.download(files.require(o.letterFileId));
        });
    }

    /** Records accept or decline with time and IP. Only a sent, unexpired offer can be decided, once. */
    OfferView decide(String token, boolean accept, String ip) {
        guards.token(ip);
        Offer found = byOfferToken(token);
        return run(found.getOrgId(), () -> {
            Offer o = offers.findById(found.getId()).orElseThrow();
            expireIfDue(o);
            if (o.status != OfferStatus.SENT) throw ApiException.conflict("OFFER_" + o.status, "This offer can no longer be answered");
            o.status = accept ? OfferStatus.ACCEPTED : OfferStatus.DECLINED;
            o.decidedAt = Instant.now();
            o.decisionIp = ip;
            Application a = applications.findInOrg(o.applicationId).orElseThrow();
            Job j = jobs.findInOrg(a.jobId).orElseThrow();
            Candidate c = candidates.findById(a.candidateId).orElseThrow();
            support.tellTeam(j, c.name() + (accept ? " accepted" : " declined") + " the offer for " + j.title,
                    "/recruitment/applications/" + a.getId());
            audit.record(accept ? "offer.accepted" : "offer.declined", "offer", o.getId(), ip);
            return offerView(o);
        });
    }

    // ---------- Custom apply domain and talent pool ----------

    DomainResponse domain(String host, String ip) {
        guards.read(ip);
        String h = host == null ? "" : host.toLowerCase(Locale.ROOT).replaceAll(":\\d+$", "");
        return settingsRepo.findByCustomApplyDomain(h).map(s -> new DomainResponse(s.publicSlug))
                .orElseThrow(() -> ApiException.notFound("Careers site"));
    }

    RenewResponse renewTalentPool(String token, String ip) {
        guards.token(ip);
        Candidate found = candidates.findByRenewTokenHash(CareersSupport.hash(token))
                .orElseThrow(() -> ApiException.notFound("Link"));
        return run(found.getOrgId(), () -> {
            Candidate c = candidates.findById(found.getId()).orElseThrow();
            Settings s = support.settings();
            c.retentionUntil = Instant.now().plus(Duration.ofDays(30L * s.talentPoolRetentionMonths));
            c.renewTokenHash = null;
            c.talentPoolConsent = true;
            c.consentAt = Instant.now();
            audit.record("talent_pool.renew", "candidate", c.getId(), null);
            return new RenewResponse(c.retentionUntil);
        });
    }

    // ---------- Helpers ----------

    private Settings settings(String orgSlug) {
        return settingsRepo.findByPublicSlug(orgSlug).orElseThrow(() -> ApiException.notFound("Careers site"));
    }

    private <T> T inOrg(String orgSlug, Function<Settings, T> work) {
        Settings s = settings(orgSlug);
        return run(s.getOrgId(), () -> work.apply(support.settings()));
    }

    private <T> T run(UUID orgId, Supplier<T> work) {
        return CareersSupport.inOrg(orgId, () -> tx.execute(status -> work.get()));
    }

    private Job openJob(String slug) {
        Job j = jobs.findBySlug(slug).orElseThrow(() -> ApiException.notFound("Job"));
        if (!JobService.publiclyOpen(j, Instant.now())) {
            throw new ApiException(HttpStatus.GONE, "JOB_CLOSED", "This job is no longer taking applications");
        }
        return j;
    }

    private Upload upload(UUID id, Job j, String kind) {
        Upload u = uploads.findById(id).filter(x -> x.jobId.equals(j.getId()) && kind.equals(x.kind))
                .orElseThrow(() -> ApiException.unprocessable("UPLOAD_NOT_FOUND", "Upload your " + ("cv".equals(kind) ? "CV" : "file") + " again"));
        if (u.usedAt != null || u.expiresAt.isBefore(Instant.now())) {
            throw ApiException.unprocessable("UPLOAD_EXPIRED", "Your upload expired. Upload the file again.");
        }
        return u;
    }

    private void attachCv(Application a, Upload u) {
        StoredFile f = files.require(u.fileId);
        a.cvFileId = f.getId();
        CvText.Extracted text = CvText.extract(files.read(f), f.getMime());
        a.cvText = text.text();
        a.cvTextStatus = text.status();
    }

    private void attach(Application a, Upload u, String kind, String questionKey) {
        AppFile f = new AppFile();
        f.applicationId = a.getId();
        f.kind = kind;
        f.fileId = u.fileId;
        f.questionKey = questionKey;
        appFiles.save(f);
        u.usedAt = Instant.now();
    }

    private List<PublicJob> openJobs(Settings s) {
        List<Job> open = jobs.findByStatusOrderByPublishedAtDesc(JobStatus.PUBLISHED).stream()
                .filter(j -> JobService.publiclyOpen(j, Instant.now())).toList();
        Map<UUID, String> depts = departments.findAllById(open.stream().map(j -> j.departmentId).filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet())).stream().collect(Collectors.toMap(Department::getId, Department::getName));
        return open.stream().map(j -> summary(s, j, depts.get(j.departmentId))).toList();
    }

    private PublicJob summary(Settings s, Job j, String department) {
        return new PublicJob(j.slug, j.title, department, locations(j), lower(j.workplaceType), lower(j.employmentType), j.summary,
                j.showSalary && (j.salaryMin != null || j.salaryMax != null)
                        ? new PublicSalary(j.salaryMin, j.salaryMax, j.salaryCurrency, lower(j.salaryPeriod)) : null,
                j.publishedAt, j.deadlineAt, support.detailUrl(s, j), support.applyUrl(s, j, "website"),
                null, null, null, null);
    }

    private PublicJob detail(Settings s, Job j) {
        String department = j.departmentId == null ? null : departments.findById(j.departmentId).map(Department::getName).orElse(null);
        PublicJob sum = summary(s, j, department);
        MatchScorer.Requirements req = ScoreService.requirements(j);
        Map<String, String> labels = support.skillLabels();
        Function<List<String>, List<String>> named = keys -> keys == null ? List.of() : keys.stream().map(k -> labels.getOrDefault(k, k)).toList();
        PublicRequirements pub = new PublicRequirements(req.minEducation(), req.minYears(),
                named.apply(req.requiredSkills() == null ? List.of() : req.requiredSkills().stream().map(MatchScorer.RequiredSkill::skill).toList()),
                named.apply(req.niceToHave()), req.certifications() == null ? List.of() : req.certifications(),
                req.languages() == null ? List.of() : req.languages());
        return new PublicJob(sum.slug(), sum.title(), sum.department(), sum.locations(), sum.workplaceType(), sum.employmentType(),
                sum.summary(), sum.salary(), sum.postedAt(), sum.deadlineAt(), sum.detailUrl(), sum.applyUrl(),
                j.descriptionHtml, pub, j.openings, jsonLd(s, j, sum));
    }

    /** schema.org JobPosting for Google's job search. */
    private Map<String, Object> jsonLd(Settings s, Job j, PublicJob sum) {
        Map<String, Object> org = new LinkedHashMap<>();
        org.put("@type", "Organization");
        org.put("name", orgs.require(s.getOrgId()).getName());
        org.put("sameAs", support.careersPageUrl(s));
        String logo = JobService.branding(s).get("logo");
        if (logo != null) org.put("logo", logo);
        Map<String, Object> ld = new LinkedHashMap<>();
        ld.put("@context", "https://schema.org/");
        ld.put("@type", "JobPosting");
        ld.put("title", j.title);
        ld.put("description", j.descriptionHtml == null ? (j.summary == null ? j.title : j.summary) : j.descriptionHtml);
        ld.put("identifier", Map.of("@type", "PropertyValue", "name", org.get("name"), "value", j.referenceCode));
        ld.put("datePosted", j.publishedAt == null ? null : j.publishedAt.toString());
        if (j.deadlineAt != null) ld.put("validThrough", j.deadlineAt.toString());
        ld.put("employmentType", switch (j.employmentType) {
            case "PART_TIME" -> "PART_TIME";
            case "CONTRACT" -> "CONTRACTOR";
            case "INTERNSHIP", "ATTACHMENT" -> "INTERN";
            default -> "FULL_TIME";
        });
        ld.put("hiringOrganization", org);
        // ponytail: country fixed to Kenya; add an org country setting if roles open elsewhere.
        List<Map<String, Object>> places = new ArrayList<>();
        for (String l : sum.locations()) {
            places.add(Map.of("@type", "Place", "address", Map.of("@type", "PostalAddress", "addressLocality", l, "addressCountry", "KE")));
        }
        if (!places.isEmpty()) ld.put("jobLocation", places);
        if ("REMOTE".equals(j.workplaceType)) {
            ld.put("jobLocationType", "TELECOMMUTE");
            ld.put("applicantLocationRequirements", Map.of("@type", "Country", "name", "Kenya"));
        }
        if (sum.salary() != null) {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("@type", "QuantitativeValue");
            if (j.salaryMin != null) value.put("minValue", j.salaryMin);
            if (j.salaryMax != null) value.put("maxValue", j.salaryMax);
            value.put("unitText", j.salaryPeriod);
            ld.put("baseSalary", Map.of("@type", "MonetaryAmount", "currency", j.salaryCurrency, "value", value));
        }
        ld.put("directApply", true);
        ld.put("url", sum.detailUrl());
        ld.values().removeIf(java.util.Objects::isNull);
        return ld;
    }

    private Application byStatusToken(String token) {
        return applications.findByStatusTokenHash(CareersSupport.hash(token)).filter(a -> a.anonymizedAt == null)
                .orElseThrow(() -> ApiException.notFound("Application"));
    }

    private Offer byOfferToken(String token) {
        return offers.findByDecisionTokenHash(CareersSupport.hash(token)).orElseThrow(() -> ApiException.notFound("Offer"));
    }

    private StatusResponse statusOf(Application a) {
        Job j = jobs.findInOrg(a.jobId).orElseThrow();
        Stage st = stages.findById(a.stageId).orElseThrow();
        Settings s = support.settings();
        Instant now = Instant.now();
        List<PublicInterview> upcoming = interviews.findByApplicationIdOrderByStartsAt(a.getId()).stream()
                .filter(i -> "SCHEDULED".equals(i.status) && i.endsAt().isAfter(now))
                .map(i -> new PublicInterview(i.getId(), i.round, i.startsAt, i.durationMin, i.mode, i.venue, i.meetingUrl)).toList();
        return new StatusResponse(a.referenceNo, orgs.require(a.getOrgId()).getName(), s.publicSlug, j.slug, j.title, st.candidateLabel,
                a.submittedAt, a.withdrawnAt != null, a.deleteRequestedAt != null, open(st), canUpdateCv(a), upcoming,
                support.careersPageUrl(s));
    }

    private static boolean open(Stage s) {
        return s.kind == StageKind.ACTIVE || s.kind == StageKind.ON_HOLD;
    }

    private boolean canUpdateCv(Application a) {
        List<Stage> all = stages.findByJobIdOrderByPosition(a.jobId);
        return a.anonymizedAt == null && !all.isEmpty() && all.getFirst().getId().equals(a.stageId);
    }

    private OfferView offerView(Offer o) {
        expireIfDue(o);
        Application a = applications.findInOrg(o.applicationId).orElseThrow();
        Job j = jobs.findInOrg(a.jobId).orElseThrow();
        Candidate c = candidates.findById(a.candidateId).orElseThrow();
        return new OfferView(orgs.require(o.getOrgId()).getName(), c.name(), j.title, o.positionTitle, o.salary, o.currency, o.startDate,
                o.contractType, o.probationMonths, o.expiresAt, o.status, o.decidedAt);
    }

    private static void expireIfDue(Offer o) {
        if (o.status == OfferStatus.SENT && o.expiresAt.isBefore(Instant.now())) o.status = OfferStatus.EXPIRED;
    }

    private static List<String> locations(Job j) {
        return Json.read(j.locations, new TypeReference<List<String>>() {
        });
    }

    private static String source(String src, String ref) {
        if (ref != null && !ref.isBlank()) return "referral";
        if (src == null || src.isBlank()) return "direct";
        String s = src.trim().toLowerCase(Locale.ROOT);
        return SOURCES.contains(s) ? s : "other";
    }

    /** Kenyan numbers become 2547…/2541…; other countries are kept as + and digits. */
    static String phone(String raw) {
        var ke = PhoneNumbers.normalize(raw);
        if (ke.isPresent()) return ke.get();
        String digits = raw.replaceAll("[\\s\\-().]", "");
        if (!digits.matches("^\\+?\\d{8,15}$")) {
            throw ApiException.unprocessable("INVALID_PHONE", "Enter a phone number with its country code, like +254712345678");
        }
        return digits.startsWith("+") ? digits : "+" + digits;
    }

    private static String lower(String s) {
        return s == null ? null : s.toLowerCase(Locale.ROOT);
    }

    private static boolean contains(String haystack, String needle) {
        return haystack != null && haystack.toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT).trim());
    }

    private static String xml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
