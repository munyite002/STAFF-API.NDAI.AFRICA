package com.ndai.staff.recruitment;

import com.ndai.staff.audit.AuditService;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.Csv;
import com.ndai.staff.common.Json;
import com.ndai.staff.employee.Employee;
import com.ndai.staff.employee.EmployeeRepository;
import com.ndai.staff.files.FileService;
import com.ndai.staff.files.StoredFile;
import com.ndai.staff.inbox.Event;
import com.ndai.staff.inbox.InboxService;
import com.ndai.staff.org.Department;
import com.ndai.staff.org.OrgRepositories.DepartmentRepository;
import com.ndai.staff.recruitment.RecruitmentDtos.*;
import com.ndai.staff.recruitment.RecruitmentRecords.*;
import com.ndai.staff.security.CurrentUser;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** The recruiter side: applicants, pipeline moves, notes, candidates, talent pool, referrals and reports (spec 4, 6.3). */
@Service
class ApplicationService {

    static final ZoneId NAIROBI = ZoneId.of("Africa/Nairobi");

    private final ApplicationRepo applications;
    private final CandidateRepo candidates;
    private final JobRepo jobs;
    private final StageRepo stages;
    private final StageMoveRepo moves;
    private final NoteRepo notes;
    private final AppFileRepo appFiles;
    private final CandidateEmailRepo emails;
    private final ReferralRepo referrals;
    private final InterviewRepo interviews;
    private final ScorecardRepo scorecards;
    private final OfferRepo offers;
    private final EmployeeRepository employees;
    private final DepartmentRepository departments;
    private final FileService files;
    private final CareersSupport support;
    private final Access access;
    private final ScoreService scorer;
    private final InboxService inbox;
    private final AuditService audit;

    ApplicationService(ApplicationRepo applications, CandidateRepo candidates, JobRepo jobs, StageRepo stages, StageMoveRepo moves,
                       NoteRepo notes, AppFileRepo appFiles, CandidateEmailRepo emails, ReferralRepo referrals,
                       InterviewRepo interviews, ScorecardRepo scorecards, OfferRepo offers,
                       EmployeeRepository employees, DepartmentRepository departments, FileService files, CareersSupport support, Access access, ScoreService scorer,
                       InboxService inbox, AuditService audit) {
        this.applications = applications;
        this.candidates = candidates;
        this.jobs = jobs;
        this.stages = stages;
        this.moves = moves;
        this.notes = notes;
        this.appFiles = appFiles;
        this.emails = emails;
        this.referrals = referrals;
        this.interviews = interviews;
        this.scorecards = scorecards;
        this.offers = offers;
        this.employees = employees;
        this.departments = departments;
        this.files = files;
        this.support = support;
        this.access = access;
        this.scorer = scorer;
        this.inbox = inbox;
        this.audit = audit;
    }

    // ---------- Applicants of a job ----------

    @Transactional(readOnly = true)
    List<ApplicationRow> list(UUID jobId, UUID stageId, String bucket, String eligibility, Integer minScore, List<String> skills,
                              String source, String tag, String q, boolean suggestedOnly) {
        Job j = access.jobToView(jobId);
        List<Application> all = applications.findByJobIdOrderBySubmittedAtDesc(j.getId());
        Map<UUID, Stage> stageById = stageMap(j);
        Map<UUID, Candidate> people = candidates.findAllById(all.stream().map(a -> a.candidateId).toList()).stream()
                .collect(Collectors.toMap(Candidate::getId, Function.identity()));
        Set<UUID> suggested = suggested(j, all, stageById);
        boolean seesNames = !j.blindReview || CurrentUser.get().isHr();
        int interviewPos = interviewPosition(stageById.values());
        String needle = q == null || q.isBlank() ? null : q.toLowerCase(Locale.ROOT).trim();
        return all.stream()
                .filter(a -> stageId == null || stageId.equals(a.stageId))
                .filter(a -> bucket == null || bucket.equalsIgnoreCase(a.matchBucket))
                .filter(a -> eligibility == null || eligibility.equalsIgnoreCase(a.eligibility))
                .filter(a -> minScore == null || (a.matchScore != null && a.matchScore >= minScore))
                .filter(a -> source == null || source.equalsIgnoreCase(a.source))
                .filter(a -> tag == null || List.of(a.tags).contains(tag))
                .filter(a -> skills == null || skills.isEmpty() || new HashSet<>(ScoreService.foundSkills(a)).containsAll(skills))
                .filter(a -> !suggestedOnly || suggested.contains(a.getId()))
                .filter(a -> needle == null || matches(people.get(a.candidateId), a, needle))
                .sorted(Comparator.comparing((Application a) -> "ELIGIBLE".equals(a.eligibility) ? 0 : 1)
                        .thenComparing(a -> a.matchScore == null ? -1 : a.matchScore, Comparator.reverseOrder())
                        .thenComparing(a -> a.submittedAt))
                .map(a -> {
                    Candidate c = people.get(a.candidateId);
                    Stage s = stageById.get(a.stageId);
                    boolean hide = !seesNames && s.position < interviewPos;
                    Object years = ScoreService.answers(a).get("yearsExperience");
                    return new ApplicationRow(a.getId(), a.candidateId, hide ? "Candidate " + a.referenceNo : c.name(), a.referenceNo,
                            s.getId(), s.name, s.kind, a.matchScore, a.matchBucket, a.eligibility, suggested.contains(a.getId()),
                            a.source, c.location, years == null ? null : FormRules.number(years), List.of(a.tags), a.reviewerId,
                            a.submittedAt);
                }).toList();
    }

    private static boolean matches(Candidate c, Application a, String needle) {
        return a.referenceNo.toLowerCase(Locale.ROOT).contains(needle) || (c != null && (c.name().toLowerCase(Locale.ROOT).contains(needle)
                || c.email.toLowerCase(Locale.ROOT).contains(needle)));
    }

    /**
     * Suggested shortlist: eligible, active applications scoring at least the job's threshold, best first, capped at the
     * job's shortlist size (default 3 x openings). Only a filter: nobody is moved to Shortlisted automatically.
     */
    Set<UUID> suggested(Job j, List<Application> all, Map<UUID, Stage> stageById) {
        int cap = j.shortlistCap(support.settings().shortlistMultiplier);
        return all.stream()
                .filter(a -> "ELIGIBLE".equals(a.eligibility) && a.matchScore != null && a.matchScore >= j.shortlistThreshold)
                .filter(a -> stageById.get(a.stageId).kind == StageKind.ACTIVE)
                .sorted(Comparator.comparing((Application a) -> a.matchScore).reversed())
                .limit(cap).map(Application::getId).collect(Collectors.toSet());
    }

    @Transactional
    ApplicationDetail get(UUID id) {
        Access.Seen seen = access.application(id);
        Application a = seen.application();
        Job j = seen.job();
        Candidate c = candidates.findById(a.candidateId).orElseThrow();
        Map<UUID, Stage> stageById = stageMap(j);
        Stage stage = stageById.get(a.stageId);
        boolean recruiter = seen.level() == Access.Level.RECRUITER;
        boolean payVisible = seen.level().compareTo(Access.Level.HIRING_MANAGER) >= 0;
        boolean blind = j.blindReview && !CurrentUser.get().isHr() && stage.position < interviewPosition(stageById.values());
        Map<String, Object> answers = new LinkedHashMap<>(ScoreService.answers(a));
        if (!payVisible) FormRules.PAY_KEYS.forEach(answers::remove);
        if (blind) answers.remove("linkedinUrl");
        CandidateCard card = blind
                ? new CandidateCard(c.getId(), "Candidate " + a.referenceNo, null, null, c.location, c.currentTitle, c.currentEmployer, null, null, true)
                : new CandidateCard(c.getId(), c.name(), c.email, c.phone, c.location, c.currentTitle, c.currentEmployer, c.linkedinUrl,
                c.portfolioUrl, false);
        List<FileView> fileViews = appFiles.findByApplicationId(a.getId()).stream().map(f -> {
            StoredFile sf = files.require(f.fileId);
            return new FileView(f.fileId, f.kind, sf.getFilename(), sf.getMime(), sf.getSize(), f.questionKey);
        }).toList();
        List<HistoryView> history = moves.findByApplicationIdOrderByAt(a.getId()).stream()
                .map(m -> new HistoryView(m.fromStageId == null ? null : name(stageById, m.fromStageId), name(stageById, m.toStageId),
                        m.reason, m.actorId, m.at)).toList();
        List<OtherApplication> others = payVisible ? applications.findByCandidateIdOrderBySubmittedAtDesc(c.getId()).stream()
                .filter(o -> !o.getId().equals(a.getId())).map(this::other).toList() : List.of();
        List<EmailView> sent = payVisible ? emails.findByApplicationIdOrderByCreatedAt(a.getId()).stream()
                .map(e -> new EmailView(e.templateKey, e.subject, e.status, e.sendAfter, e.sentAt)).toList() : List.of();
        audit.record("application.view", "application", a.getId(), null);
        return new ApplicationDetail(a.getId(), j.getId(), j.title, card, a.referenceNo, stage.getId(), stage.name, stage.kind,
                a.eligibility, a.knockoutFailures == null ? List.of() : Json.read(a.knockoutFailures, new TypeReference<List<String>>() {
        }), a.matchScore, a.matchBucket, a.matchBreakdown == null ? null : Json.read(a.matchBreakdown, Object.class),
                a.scoringVersion, answers, fileViews, a.cvTextStatus, List.of(a.tags), a.reviewerId, a.source,
                a.utm == null ? Map.of() : Json.read(a.utm, new TypeReference<Map<String, String>>() {
                }), recruiter ? a.referrerEmployeeId : null, a.rejectReason, a.submittedAt, a.withdrawnAt, a.hiredAt, a.employeeId,
                history, others, sent,
                new ApplicationPermissions(recruiter, payVisible, seen.level().compareTo(Access.Level.HIRING_MANAGER) >= 0, recruiter, recruiter));
    }

    private OtherApplication other(Application o) {
        Job oj = jobs.findById(o.jobId).orElseThrow();
        Stage s = stages.findById(o.stageId).orElseThrow();
        return new OtherApplication(o.getId(), oj.getId(), oj.title, s.name, o.submittedAt);
    }

    /** Streams the CV for the inline viewer; every view is audited. */
    @Transactional
    ResponseEntity<byte[]> cv(UUID id) {
        Access.Seen seen = access.application(id);
        if (seen.application().cvFileId == null) throw ApiException.notFound("CV");
        audit.record("application.cv_view", "application", id, null);
        return files.download(files.require(seen.application().cvFileId));
    }

    @Transactional
    ResponseEntity<byte[]> file(UUID id, UUID fileId) {
        Access.Seen seen = access.application(id);
        AppFile f = appFiles.findByApplicationId(id).stream().filter(x -> x.fileId.equals(fileId)).findFirst()
                .orElseThrow(() -> ApiException.notFound("File"));
        audit.record("application.file_view", "application", seen.application().getId(), f.kind);
        return files.download(files.require(f.fileId));
    }

    // ---------- Moving through the pipeline ----------

    @Transactional
    ApplicationDetail move(UUID id, MoveRequest r) {
        Access.Seen seen = access.applicationAsRecruiter(id);
        Stage to = stage(seen.job(), r.stageId());
        moveTo(seen.application(), seen.job(), to, r.reason(), r.rejectReason(), r.sendEmail());
        return get(id);
    }

    /**
     * Every move records who, when, from, to and why. Rejected needs a reason and, by default, sends the regret email a few
     * days later so it doesn't look automated. Other stages email only when asked and when they have a template.
     */
    void moveTo(Application a, Job j, Stage to, String reason, RejectReason rejectReason, SendEmail send) {
        if (to.getId().equals(a.stageId)) return;
        if (a.anonymizedAt != null) throw ApiException.conflict("ANONYMIZED", "This application was anonymized");
        if (to.kind == StageKind.REJECTED && rejectReason == null) {
            throw ApiException.unprocessable("REASON_REQUIRED", "Choose why this candidate is rejected");
        }
        if (to.kind == StageKind.HIRED && a.employeeId == null) {
            throw ApiException.conflict("CONVERT_FIRST", "Use \"Convert to employee\" on an accepted offer to hire");
        }
        // A move cancels emails still waiting from an earlier move (a regret not yet sent, for example).
        emails.findByApplicationIdOrderByCreatedAt(a.getId()).stream().filter(e -> "SCHEDULED".equals(e.status))
                .forEach(e -> e.status = "CANCELLED");
        StageMove m = new StageMove();
        m.applicationId = a.getId();
        m.fromStageId = a.stageId;
        m.toStageId = to.getId();
        m.reason = rejectReason == null ? reason : rejectReason.name() + (reason == null ? "" : ": " + reason);
        m.actorId = actorUserId();
        moves.save(m);
        a.stageId = to.getId();
        a.autoRejectAt = null;
        a.rejectReason = to.kind == StageKind.REJECTED ? rejectReason.name() : null;
        if (to.kind == StageKind.WITHDRAWN) a.withdrawnAt = Instant.now();
        if (to.kind == StageKind.HIRED) a.hiredAt = Instant.now();

        SendEmail mode = send != null ? send : to.kind == StageKind.REJECTED ? SendEmail.LATER : SendEmail.NO;
        String template = to.emailTemplate != null ? to.emailTemplate : to.kind == StageKind.REJECTED ? "REGRET" : null;
        if (mode != SendEmail.NO && template != null) {
            Settings s = support.settings();
            Candidate c = candidates.findById(a.candidateId).orElseThrow();
            Instant when = mode == SendEmail.LATER ? Instant.now().plus(Duration.ofDays(s.regretDelayDays)) : null;
            support.email(s, template, a, c, j.title, Map.of(), when);
        }
        if (a.referrerEmployeeId != null) {
            Candidate c = candidates.findById(a.candidateId).orElseThrow();
            inbox.notify(a.referrerEmployeeId, Event.RECRUITMENT, "Your referral " + c.firstName + ": " + to.candidateLabel, null,
                    "/careers/referrals");
        }
        audit.record("application.move", "application", a.getId(), to.name);
    }

    @Transactional
    BulkResponse bulk(BulkRequest r) {
        int n = 0;
        for (UUID id : r.ids()) {
            Access.Seen seen = access.applicationAsRecruiter(id);
            Application a = seen.application();
            switch (r.action()) {
                case MOVE -> {
                    if (r.stageId() == null) throw ApiException.badRequest("Choose a stage");
                    moveTo(a, seen.job(), stage(seen.job(), r.stageId()), null, r.rejectReason(), r.sendEmail());
                }
                case REJECT -> moveTo(a, seen.job(), stageOfKind(seen.job(), StageKind.REJECTED), null,
                        r.rejectReason() == null ? RejectReason.OTHER : r.rejectReason(), r.sendEmail());
                case TAG -> {
                    if (r.tag() == null || r.tag().isBlank()) throw ApiException.badRequest("Enter a tag");
                    Set<String> tags = new java.util.LinkedHashSet<>(List.of(a.tags));
                    tags.add(r.tag().trim());
                    a.tags = tags.toArray(String[]::new);
                }
                case ASSIGN -> {
                    if (r.reviewerId() != null) employees.findInOrg(r.reviewerId()).orElseThrow(() -> ApiException.notFound("Reviewer"));
                    a.reviewerId = r.reviewerId();
                    if (r.reviewerId() != null) {
                        inbox.notify(r.reviewerId(), Event.RECRUITMENT, "Application to review for " + seen.job().title, null,
                                "/recruitment/applications/" + a.getId());
                    }
                }
            }
            n++;
        }
        audit.record("application.bulk", "application", null, r.action() + " x" + n);
        return new BulkResponse(n);
    }

    @Transactional
    byte[] export(List<UUID> ids) {
        List<List<Object>> rows = new ArrayList<>();
        for (UUID id : ids) {
            Access.Seen seen = access.applicationAsRecruiter(id);
            Application a = seen.application();
            Candidate c = candidates.findById(a.candidateId).orElseThrow();
            rows.add(List.of(a.referenceNo, c.name(), c.email, nz(c.phone), nz(c.location), seen.job().title,
                    stages.findById(a.stageId).map(s -> s.name).orElse(""), a.matchScore == null ? "" : a.matchScore,
                    nz(a.matchBucket), a.eligibility, a.source, a.submittedAt.toString()));
        }
        audit.record("application.export", "application", null, String.valueOf(rows.size()));
        return Csv.write(List.of("Reference", "Name", "Email", "Phone", "Location", "Job", "Stage", "Score", "Bucket", "Eligibility",
                "Source", "Applied"), rows);
    }

    // ---------- Notes ----------

    @Transactional(readOnly = true)
    List<NoteResponse> notes(UUID id) {
        access.application(id);
        List<Note> list = notes.findByApplicationIdOrderByCreatedAt(id);
        Map<UUID, String> names = names(list.stream().map(n -> n.authorId).filter(java.util.Objects::nonNull).toList());
        return list.stream().map(n -> note(n, names)).toList();
    }

    @Transactional
    NoteResponse addNote(UUID id, NoteRequest r) {
        Access.Seen seen = access.application(id);
        Note n = new Note();
        n.applicationId = id;
        n.authorId = CurrentUser.get().requireEmployeeId();
        n.body = r.body().trim();
        List<UUID> mentioned = r.mentions() == null ? List.of() : r.mentions().stream().distinct().toList();
        Map<UUID, String> found = names(mentioned);
        n.mentions = found.keySet().stream().map(UUID::toString).toArray(String[]::new);
        notes.save(n);
        inbox.notify(new ArrayList<>(found.keySet()), Event.RECRUITMENT, "You were mentioned on an application for " + seen.job().title,
                null, "/recruitment/applications/" + id);
        audit.record("application.note", "application", id, null);
        return note(n, names(List.of(n.authorId)));
    }

    @Transactional
    NoteResponse editNote(UUID id, UUID noteId, NoteRequest r) {
        access.application(id);
        Note n = ownNote(id, noteId);
        n.body = r.body().trim();
        audit.record("application.note_edit", "application", id, null);
        return note(n, names(List.of(n.authorId)));
    }

    @Transactional
    void deleteNote(UUID id, UUID noteId) {
        access.application(id);
        notes.delete(ownNote(id, noteId));
        audit.record("application.note_delete", "application", id, null);
    }

    private Note ownNote(UUID applicationId, UUID noteId) {
        Note n = notes.findById(noteId).filter(x -> x.applicationId.equals(applicationId))
                .orElseThrow(() -> ApiException.notFound("Note"));
        if (!CurrentUser.get().isSelf(n.authorId)) throw ApiException.forbidden();
        return n;
    }

    private static NoteResponse note(Note n, Map<UUID, String> names) {
        return new NoteResponse(n.getId(), n.authorId, names.get(n.authorId), n.body, List.of(n.mentions).stream().map(UUID::fromString).toList(),
                n.createdAt, n.updatedAt);
    }

    // ---------- Candidates and the talent pool ----------

    @Transactional(readOnly = true)
    List<CandidateRow> candidates(String q) {
        Access.requireRecruiter();
        String like = q == null || q.isBlank() ? null : "%" + q.toLowerCase(Locale.ROOT).trim() + "%";
        return rows(candidates.search(like));
    }

    @Transactional(readOnly = true)
    CandidateDetail candidate(UUID id) {
        Access.requireRecruiter();
        Candidate c = candidates.findById(id).filter(x -> x.getOrgId().equals(CurrentUser.get().orgId()))
                .orElseThrow(() -> ApiException.notFound("Candidate"));
        return new CandidateDetail(rows(List.of(c)).getFirst(), c.linkedinUrl, c.portfolioUrl, c.currentTitle, c.currentEmployer,
                applications.findByCandidateIdOrderBySubmittedAtDesc(c.getId()).stream().map(this::other).toList());
    }

    @Transactional(readOnly = true)
    List<CandidateRow> talentPool(String skill, String location, Double minYears, String tag) {
        Access.requireRecruiter();
        return rows(candidates.pool(Instant.now()).stream()
                .filter(c -> skill == null || List.of(c.skills).contains(skill))
                .filter(c -> location == null || (c.location != null && c.location.toLowerCase(Locale.ROOT).contains(location.toLowerCase(Locale.ROOT))))
                .filter(c -> minYears == null || (c.yearsExperience != null && c.yearsExperience.doubleValue() >= minYears))
                .filter(c -> tag == null || List.of(c.tags).contains(tag)).toList());
    }

    @Transactional
    void invite(UUID candidateId, PoolInviteRequest r) {
        Access.requireRecruiter();
        Candidate c = candidates.findById(candidateId).filter(x -> x.getOrgId().equals(CurrentUser.get().orgId()))
                .filter(x -> x.talentPoolConsent && x.anonymizedAt == null && x.retentionUntil != null && x.retentionUntil.isAfter(Instant.now()))
                .orElseThrow(() -> ApiException.notFound("Talent pool candidate"));
        Job j = access.job(r.jobId());
        if (!JobService.publiclyOpen(j, Instant.now())) throw ApiException.conflict("JOB_NOT_OPEN", "This job isn't open on the website");
        Settings s = support.settings();
        support.email(s, "TALENT_POOL_INVITE", null, c, j.title, Map.of("applyLink", support.applyUrl(s, j, "talent_pool")), null);
        audit.record("talent_pool.invite", "candidate", c.getId(), j.referenceCode);
    }

    /** HR completes a deletion request (or acts on their own): personal data goes now; reporting fields stay. */
    @Transactional
    void anonymize(UUID candidateId) {
        Access.requireRecruiter();
        Candidate c = candidates.findById(candidateId).filter(x -> x.getOrgId().equals(CurrentUser.get().orgId()))
                .orElseThrow(() -> ApiException.notFound("Candidate"));
        if (applications.findByCandidateIdOrderBySubmittedAtDesc(c.getId()).stream().anyMatch(a -> a.employeeId != null)) {
            throw ApiException.conflict("HIRED", "This person was hired; their data now lives on the employee record");
        }
        anonymizeCandidate(c);
        inbox.completeTasks("candidate", c.getId());
        audit.record("candidate.anonymize", "candidate", c.getId(), null);
    }

    /** Removes name, contacts, CV, free-text answers, files, notes and emails; keeps job, stages, source and score. */
    void anonymizeCandidate(Candidate c) {
        Instant now = Instant.now();
        for (Application a : applications.findByCandidateIdOrderBySubmittedAtDesc(c.getId())) {
            for (AppFile f : appFiles.findByApplicationId(a.getId())) {
                appFiles.delete(f);
                appFiles.flush();
                deleteFileQuietly(f.fileId);
            }
            UUID cv = a.cvFileId;
            a.cvFileId = null;
            a.answers = "{}";
            a.cvText = null;
            a.matchBreakdown = null; // holds CV lines as evidence
            a.utm = null;
            a.ip = null;
            a.userAgent = null;
            a.anonymizedAt = now;
            applications.flush();
            if (cv != null) deleteFileQuietly(cv);
            notes.deleteByApplicationId(a.getId());
            emails.deleteByApplicationId(a.getId());
            for (Interview i : interviews.findByApplicationIdOrderByStartsAt(a.getId())) {
                scorecards.findByInterviewId(i.getId()).forEach(sc -> sc.comments = null);
            }
            for (Offer o : offers.findByApplicationIdOrderByCreatedAtDesc(a.getId())) {
                UUID letter = o.letterFileId;
                o.letterFileId = null;
                offers.flush();
                if (letter != null) deleteFileQuietly(letter);
            }
        }
        c.firstName = "Former";
        c.lastName = "applicant";
        c.email = "anonymized-" + c.getId() + "@invalid";
        c.phone = null;
        c.location = null;
        c.linkedinUrl = null;
        c.portfolioUrl = null;
        c.currentTitle = null;
        c.currentEmployer = null;
        c.skills = new String[0];
        c.tags = new String[0];
        c.talentPoolConsent = false;
        c.retentionUntil = null;
        c.renewTokenHash = null;
        c.anonymizedAt = now;
    }

    private void deleteFileQuietly(UUID fileId) {
        try {
            files.delete(files.require(fileId));
        } catch (RuntimeException e) {
            // Still referenced elsewhere (copied to an employee record) or already gone: keep it.
        }
    }

    private List<CandidateRow> rows(List<Candidate> list) {
        return list.stream().map(c -> {
            List<Application> apps = applications.findByCandidateIdOrderBySubmittedAtDesc(c.getId());
            return new CandidateRow(c.getId(), c.name(), c.email, c.phone, c.location, c.yearsExperience, List.of(c.skills),
                    List.of(c.tags), c.talentPoolConsent && c.retentionUntil != null && c.retentionUntil.isAfter(Instant.now()),
                    c.retentionUntil, apps.size(), apps.isEmpty() ? null : apps.getFirst().submittedAt);
        }).toList();
    }

    // ---------- Referrals and the internal job board ----------

    @Transactional
    ReferralLink referralLink() {
        UUID me = CurrentUser.get().requireEmployeeId();
        ReferralCode code = referrals.findByEmployeeId(me).orElseGet(() -> {
            ReferralCode r = new ReferralCode();
            r.employeeId = me;
            r.code = "R" + CareersSupport.suffix() + CareersSupport.suffix().substring(0, 2);
            return referrals.save(r);
        });
        Settings s = support.settings();
        List<ReferralJob> open = openJobs().stream().filter(j -> j.visibility != Visibility.INTERNAL)
                .map(j -> new ReferralJob(j.getId(), j.title, support.applyUrl(s, j, "referral") + "&ref=" + code.code)).toList();
        return new ReferralLink(code.code, open);
    }

    /** The referrer sees the stage, never the score or notes. */
    @Transactional(readOnly = true)
    List<MyReferral> myReferrals() {
        UUID me = CurrentUser.get().requireEmployeeId();
        return applications.findByReferrerEmployeeIdOrderBySubmittedAtDesc(me).stream().map(a -> {
            Candidate c = candidates.findById(a.candidateId).orElseThrow();
            return new MyReferral(c.anonymizedAt == null ? c.name() : "Former applicant", jobs.findById(a.jobId).map(j -> j.title).orElse(""),
                    stages.findById(a.stageId).map(s -> s.candidateLabel).orElse(""), a.submittedAt);
        }).toList();
    }

    @Transactional
    List<InternalJob> internalJobs() {
        CurrentUser u = CurrentUser.get();
        Settings s = support.settings();
        String code = u.employeeId() == null ? null : referrals.findByEmployeeId(u.employeeId()).map(r -> r.code).orElse(null);
        Set<UUID> applied = u.employeeId() == null ? Set.of() : candidates.findAll().stream()
                .filter(c -> u.employeeId().equals(c.employeeId))
                .flatMap(c -> applications.findByCandidateIdOrderBySubmittedAtDesc(c.getId()).stream()).map(a -> a.jobId)
                .collect(Collectors.toSet());
        return openJobs().stream().map(j -> new InternalJob(j.getId(), j.slug, j.title, departmentName(j),
                Json.read(j.locations, new TypeReference<List<String>>() {
                }), j.workplaceType, j.employmentType, j.summary, j.descriptionHtml, j.deadlineAt, j.visibility,
                j.visibility == Visibility.INTERNAL || code == null ? null : support.applyUrl(s, j, "referral") + "&ref=" + code,
                applied.contains(j.getId()))).toList();
    }

    /** Staff apply with their existing profile. Their manager hears only if the org setting says so. */
    @Transactional
    UUID applyInternally(UUID jobId, InternalApplyRequest r) {
        CurrentUser u = CurrentUser.get();
        UUID me = u.requireEmployeeId();
        Job j = access.job(jobId);
        if (j.status != JobStatus.PUBLISHED || (j.deadlineAt != null && !j.deadlineAt.isAfter(Instant.now()))) {
            throw ApiException.conflict("JOB_NOT_OPEN", "This job isn't taking applications");
        }
        Employee e = employees.findInOrg(me).orElseThrow(() -> ApiException.notFound("Your employee record"));
        Candidate c = candidates.findAll().stream().filter(x -> me.equals(x.employeeId)).findFirst()
                .or(() -> candidates.findByEmail(e.getWorkEmail()))
                .orElseGet(() -> {
                    Candidate n = new Candidate();
                    n.email = e.getWorkEmail();
                    n.sourceFirst = "internal";
                    return n;
                });
        c.employeeId = me;
        c.firstName = e.getFirstName();
        c.lastName = e.getLastName();
        c.phone = e.getPhone();
        candidates.saveAndFlush(c);
        if (applications.findByJobIdAndCandidateId(j.getId(), c.getId()).isPresent()) {
            throw ApiException.conflict("ALREADY_APPLIED", "You've already applied for this job");
        }
        FormRules.Form form = scorer.latestForm(j);
        Map<String, Object> answers = FormRules.clean(form, r.answers());
        Application a = newApplication(j, c, scorer.latestVersion(j), answers, "internal");
        a.cvTextStatus = "NO_TEXT";
        applications.saveAndFlush(a);
        scorer.score(a, j, c.location, support.dictionary());
        support.tellTeam(j, "Internal application for " + j.title, "/recruitment/applications/" + a.getId());
        if (support.settings().notifyManagerInternal && e.getManagerId() != null) {
            inbox.notify(e.getManagerId(), Event.RECRUITMENT, e.displayName() + " applied internally for " + j.title, null, null);
        }
        audit.record("application.internal", "application", a.getId(), j.referenceCode);
        return a.getId();
    }

    /** A new application in the job's first stage, with its status token hash (the token itself goes by email). */
    Application newApplication(Job j, Candidate c, int formVersion, Map<String, Object> answers, String source) {
        Application a = new Application();
        a.candidateId = c.getId();
        a.jobId = j.getId();
        a.formVersion = formVersion;
        a.answers = Json.write(answers);
        a.stageId = stages.findByJobIdOrderByPosition(j.getId()).getFirst().getId();
        a.source = source;
        a.referenceNo = referenceNo();
        a.statusTokenHash = CareersSupport.hash(CareersSupport.newToken());
        return a;
    }

    String referenceNo() {
        String ref;
        do {
            ref = "APP-" + CareersSupport.suffix();
        } while (applications.existsByReferenceNo(ref));
        return ref;
    }

    List<Job> openJobs() {
        Instant now = Instant.now();
        return jobs.findByStatusOrderByPublishedAtDesc(JobStatus.PUBLISHED).stream()
                .filter(j -> j.deadlineAt == null || j.deadlineAt.isAfter(now)).toList();
    }

    // ---------- Reports ----------

    @Transactional(readOnly = true)
    RecruitmentReport report(LocalDate from, LocalDate to) {
        Access.requireRecruiter();
        LocalDate start = from != null ? from : LocalDate.now(NAIROBI).minusMonths(3);
        LocalDate end = to != null ? to : LocalDate.now(NAIROBI);
        List<Application> apps = applications.findBySubmittedAtBetween(start.atStartOfDay(NAIROBI).toInstant(),
                end.plusDays(1).atStartOfDay(NAIROBI).toInstant());
        Map<UUID, Job> jobById = jobs.findAllById(apps.stream().map(a -> a.jobId).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(Job::getId, Function.identity()));
        List<JobReport> byJob = apps.stream().collect(Collectors.groupingBy(a -> a.jobId, LinkedHashMap::new, Collectors.toList()))
                .entrySet().stream().map(e -> new JobReport(e.getKey(), jobById.get(e.getKey()).title, e.getValue().size(),
                        e.getValue().stream().filter(a -> a.hiredAt != null).count(),
                        e.getValue().stream().filter(a -> a.matchScore != null).mapToInt(a -> a.matchScore).average().stream().boxed()
                                .findFirst().map(d -> Math.round(d * 10) / 10.0).orElse(null))).toList();
        Map<String, Long> bySource = apps.stream().collect(Collectors.groupingBy(a -> a.source, LinkedHashMap::new, Collectors.counting()));

        // Stage conversion: share of applicants who ever reached each stage (by stage name, in pipeline order).
        Map<UUID, Stage> allStages = new LinkedHashMap<>();
        jobById.values().forEach(j -> allStages.putAll(stageMap(j)));
        Map<UUID, Set<String>> reached = new LinkedHashMap<>();
        for (Application a : apps) reached.computeIfAbsent(a.getId(), k -> new HashSet<>()).add(name(allStages, a.stageId));
        for (StageMove m : moves.findByApplicationIdIn(apps.stream().map(Application::getId).toList())) {
            reached.computeIfAbsent(m.applicationId, k -> new HashSet<>()).add(name(allStages, m.toStageId));
        }
        List<String> order = allStages.values().stream().sorted(Comparator.comparingInt(s -> s.position)).map(s -> s.name).distinct().toList();
        List<StageConversion> conversion = order.stream().map(name -> {
            long n = reached.values().stream().filter(set -> set.contains(name)).count();
            return new StageConversion(name, n, apps.isEmpty() ? 0 : Math.round(1000.0 * n / apps.size()) / 10.0);
        }).toList();
        Double daysToHire = apps.stream().filter(a -> a.hiredAt != null)
                .mapToLong(a -> ChronoUnit.DAYS.between(a.submittedAt, a.hiredAt)).average().stream().boxed().findFirst()
                .map(d -> Math.round(d * 10) / 10.0).orElse(null);
        Map<String, Long> scores = new LinkedHashMap<>();
        for (String b : List.of("STRONG", "GOOD", "POSSIBLE", "LOW")) {
            scores.put(b, apps.stream().filter(a -> "ELIGIBLE".equals(a.eligibility) && b.equals(a.matchBucket)).count());
        }
        scores.put("NOT_ELIGIBLE", apps.stream().filter(a -> "NOT_ELIGIBLE".equals(a.eligibility)).count());
        return new RecruitmentReport(start, end, apps.size(), byJob, bySource, conversion, daysToHire, scores);
    }

    // ---------- Helpers ----------

    Map<UUID, Stage> stageMap(Job j) {
        return stages.findByJobIdOrderByPosition(j.getId()).stream()
                .collect(Collectors.toMap(Stage::getId, Function.identity(), (a, b) -> a, LinkedHashMap::new));
    }

    Stage stage(Job j, UUID stageId) {
        return stages.findById(stageId).filter(s -> s.jobId.equals(j.getId())).orElseThrow(() -> ApiException.notFound("Stage"));
    }

    Stage stageOfKind(Job j, StageKind kind) {
        return stages.findByJobIdOrderByPosition(j.getId()).stream().filter(s -> s.kind == kind).findFirst()
                .orElseThrow(() -> ApiException.notFound("Stage"));
    }

    /** Blind review hides identities until the first "Interviewing" stage. */
    static int interviewPosition(Collection<Stage> all) {
        return all.stream().filter(s -> "Interviewing".equalsIgnoreCase(s.candidateLabel)).mapToInt(s -> s.position).min()
                .orElse(Integer.MAX_VALUE);
    }

    private static String name(Map<UUID, Stage> stages, UUID id) {
        Stage s = stages.get(id);
        return s == null ? "?" : s.name;
    }

    private String departmentName(Job j) {
        return j.departmentId == null ? null : departments.findById(j.departmentId).map(Department::getName).orElse(null);
    }

    Map<UUID, String> names(List<UUID> ids) {
        if (ids.isEmpty()) return Map.of();
        return employees.findByIdIn(ids).stream().collect(Collectors.toMap(Employee::getId, Employee::displayName));
    }

    private static UUID actorUserId() {
        try {
            return CurrentUser.get().userId();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
