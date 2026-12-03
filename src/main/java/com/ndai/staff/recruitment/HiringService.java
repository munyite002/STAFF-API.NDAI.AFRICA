package com.ndai.staff.recruitment;

import com.ndai.staff.audit.AuditService;
import com.ndai.staff.auth.Invites;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.Json;
import com.ndai.staff.common.Pdf;
import com.ndai.staff.contract.Contract;
import com.ndai.staff.contract.ContractService;
import com.ndai.staff.documents.DocumentService;
import com.ndai.staff.documents.EmployeeDocument.Category;
import com.ndai.staff.employee.EmployeeService;
import com.ndai.staff.files.FileService;
import com.ndai.staff.files.StoredFile;
import com.ndai.staff.inbox.Event;
import com.ndai.staff.inbox.InboxService;
import com.ndai.staff.inbox.InboxService.NewTask;
import com.ndai.staff.inbox.TaskType;
import com.ndai.staff.org.OrganizationRepository;
import com.ndai.staff.recruitment.RecruitmentDtos.*;
import com.ndai.staff.recruitment.RecruitmentRecords.*;
import com.ndai.staff.security.CurrentUser;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Interviews, scorecards, offers and "Convert to employee" (spec 4). */
@Service
class HiringService {

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm").withZone(ApplicationService.NAIROBI);

    private final InterviewRepo interviews;
    private final PanelistRepo panelists;
    private final ScorecardRepo scorecards;
    private final OfferRepo offers;
    private final ApplicationRepo applications;
    private final CandidateRepo candidates;
    private final JobRepo jobs;
    private final AppFileRepo appFiles;
    private final Access access;
    private final ApplicationService applicationService;
    private final CareersSupport support;
    private final InboxService inbox;
    private final FileService files;
    private final EmployeeService employees;
    private final ContractService contracts;
    private final DocumentService documents;
    private final OrganizationRepository orgs;
    private final AuditService audit;

    HiringService(InterviewRepo interviews, PanelistRepo panelists, ScorecardRepo scorecards, OfferRepo offers, ApplicationRepo applications,
                  CandidateRepo candidates, JobRepo jobs, AppFileRepo appFiles, Access access, ApplicationService applicationService,
                  CareersSupport support, InboxService inbox, FileService files, EmployeeService employees, ContractService contracts,
                  DocumentService documents, OrganizationRepository orgs, AuditService audit) {
        this.interviews = interviews;
        this.panelists = panelists;
        this.scorecards = scorecards;
        this.offers = offers;
        this.applications = applications;
        this.candidates = candidates;
        this.jobs = jobs;
        this.appFiles = appFiles;
        this.access = access;
        this.applicationService = applicationService;
        this.support = support;
        this.inbox = inbox;
        this.files = files;
        this.employees = employees;
        this.contracts = contracts;
        this.documents = documents;
        this.orgs = orgs;
        this.audit = audit;
    }

    // ---------- Interviews ----------

    /** Recruiters see all; others see interviews they sit on or for jobs they manage. Defaults to the next 30 days. */
    @Transactional(readOnly = true)
    List<InterviewResponse> list(UUID applicationId, Instant from, Instant to) {
        List<Interview> found;
        if (applicationId != null) {
            access.application(applicationId);
            found = interviews.findByApplicationIdOrderByStartsAt(applicationId);
        } else {
            Instant start = from != null ? from : Instant.now().minusSeconds(86400);
            found = interviews.findByStartsAtBetweenOrderByStartsAt(start, to != null ? to : start.plusSeconds(31L * 86400));
        }
        List<InterviewResponse> out = new ArrayList<>();
        for (Interview i : found) {
            if (canSee(i)) out.add(view(i));
        }
        return out;
    }

    @Transactional(readOnly = true)
    InterviewResponse get(UUID id) {
        Interview i = interview(id);
        if (!canSee(i)) throw ApiException.notFound("Interview");
        return view(i);
    }

    @Transactional
    InterviewResponse schedule(InterviewRequest r) {
        Access.Seen seen = access.applicationAsRecruiter(r.applicationId());
        Interview i = new Interview();
        i.applicationId = r.applicationId();
        i.round = r.round();
        i.startsAt = r.startsAt();
        i.durationMin = r.durationMin();
        i.mode = r.mode();
        i.venue = r.venue();
        i.meetingUrl = blank(r.meetingUrl());
        i.createdBy = CurrentUser.get().employeeId();
        interviews.saveAndFlush(i);
        setPanel(i, r.panel());
        tellPanel(i, seen, "Interview scheduled: ");
        if (!Boolean.FALSE.equals(r.notifyCandidate())) emailCandidate(i, seen, "INTERVIEW_INVITE");
        audit.record("interview.schedule", "interview", i.getId(), i.round);
        return view(i);
    }

    @Transactional
    InterviewResponse update(UUID id, InterviewUpdate r) {
        Interview i = interview(id);
        Access.Seen seen = access.applicationAsRecruiter(i.applicationId);
        boolean moved = (r.startsAt() != null && !r.startsAt().equals(i.startsAt)) || r.mode() != null || r.venue() != null
                || r.meetingUrl() != null || r.durationMin() != null;
        if (r.round() != null) i.round = r.round();
        if (r.startsAt() != null) {
            i.startsAt = r.startsAt();
            i.reminded24hAt = null;
            i.reminded1hAt = null;
        }
        if (r.durationMin() != null) i.durationMin = r.durationMin();
        if (r.mode() != null) i.mode = r.mode();
        if (r.venue() != null) i.venue = blank(r.venue());
        if (r.meetingUrl() != null) i.meetingUrl = blank(r.meetingUrl());
        if (r.panel() != null) setPanel(i, r.panel());
        boolean cancelled = "CANCELLED".equals(r.status()) && !"CANCELLED".equals(i.status);
        if (r.status() != null) i.status = r.status();
        interviews.saveAndFlush(i);
        boolean tell = !Boolean.FALSE.equals(r.notifyCandidate());
        if (cancelled) {
            tellPanel(i, seen, "Interview cancelled: ");
            if (tell) emailCandidate(i, seen, "INTERVIEW_CANCELLED");
        } else if (moved && "SCHEDULED".equals(i.status)) {
            tellPanel(i, seen, "Interview changed: ");
            if (tell) emailCandidate(i, seen, "INTERVIEW_INVITE");
        }
        audit.record("interview.update", "interview", i.getId(), i.status);
        return view(i);
    }

    @Transactional(readOnly = true)
    ResponseEntity<byte[]> ics(UUID id) {
        Interview i = interview(id);
        if (!canSee(i)) throw ApiException.notFound("Interview");
        Application a = applications.findInOrg(i.applicationId).orElseThrow();
        Job j = jobs.findInOrg(a.jobId).orElseThrow();
        return CareersSupport.icsResponse(CareersSupport.ics(i, j.title + " interview (" + i.round + ")", null));
    }

    // ---------- Scorecards ----------

    /** Panelists see others' scorecards only after submitting their own; hiring managers and recruiters see all. */
    @Transactional(readOnly = true)
    List<ScorecardResponse> scorecards(UUID interviewId) {
        Interview i = interview(interviewId);
        if (!canSee(i)) throw ApiException.notFound("Interview");
        UUID me = CurrentUser.get().employeeId();
        Access.Level level = access.application(i.applicationId).level();
        List<Scorecard> all = scorecards.findByInterviewId(i.getId());
        boolean mineSubmitted = all.stream().anyMatch(s -> s.employeeId.equals(me) && s.submittedAt != null);
        boolean seesAll = level.compareTo(Access.Level.HIRING_MANAGER) >= 0 || mineSubmitted;
        Map<UUID, String> names = applicationService.names(all.stream().map(s -> s.employeeId).toList());
        return all.stream().filter(s -> s.employeeId.equals(me) || (seesAll && s.submittedAt != null))
                .map(s -> new ScorecardResponse(s.employeeId, names.get(s.employeeId), ratings(s), s.recommendation, s.comments,
                        s.submittedAt)).toList();
    }

    @Transactional
    ScorecardResponse saveScorecard(UUID interviewId, ScorecardRequest r) {
        Interview i = interview(interviewId);
        UUID me = CurrentUser.get().requireEmployeeId();
        if (panelists.findByInterviewId(i.getId()).stream().noneMatch(p -> p.employeeId.equals(me))) {
            throw ApiException.forbidden();
        }
        Scorecard s = scorecards.findByInterviewIdAndEmployeeId(i.getId(), me).orElseGet(() -> {
            Scorecard n = new Scorecard();
            n.interviewId = i.getId();
            n.employeeId = me;
            return n;
        });
        if (s.submittedAt != null) throw ApiException.conflict("SUBMITTED", "This scorecard was already submitted");
        if (r.ratings() != null) s.ratings = Json.write(r.ratings());
        if (r.recommendation() != null) s.recommendation = r.recommendation().name();
        if (r.comments() != null) s.comments = r.comments();
        if (r.submit()) {
            if (s.recommendation == null) throw ApiException.unprocessable("RECOMMENDATION_REQUIRED", "Choose an overall recommendation");
            s.submittedAt = Instant.now();
            inbox.completeTasks("interview", i.getId());
        }
        scorecards.save(s);
        return new ScorecardResponse(me, null, ratings(s), s.recommendation, s.comments, s.submittedAt);
    }

    // ---------- Offers ----------

    @Transactional(readOnly = true)
    List<OfferResponse> offers(UUID applicationId) {
        if (applicationId != null) {
            access.applicationAsRecruiter(applicationId);
            return offers.findByApplicationIdOrderByCreatedAtDesc(applicationId).stream().map(this::view).toList();
        }
        Access.requireRecruiter();
        return offers.findAllByOrderByCreatedAtDesc().stream().map(this::view).toList();
    }

    @Transactional(readOnly = true)
    OfferResponse offer(UUID id) {
        return view(offerAsRecruiter(id));
    }

    @Transactional
    OfferResponse createOffer(OfferRequest r) {
        access.applicationAsRecruiter(r.applicationId());
        Offer o = new Offer();
        o.applicationId = r.applicationId();
        o.createdBy = CurrentUser.get().employeeId();
        fill(o, r);
        offers.save(o);
        audit.record("offer.create", "offer", o.getId(), null);
        return view(o);
    }

    @Transactional
    OfferResponse updateOffer(UUID id, OfferRequest r) {
        Offer o = offerAsRecruiter(id);
        if (o.status != OfferStatus.DRAFT && o.status != OfferStatus.APPROVED) {
            throw ApiException.conflict("OFFER_LOCKED", "A sent offer can't change; make a new one");
        }
        fill(o, r);
        o.status = OfferStatus.DRAFT; // changes need approval again
        o.approvedBy = null;
        return view(o);
    }

    @Transactional
    void deleteOffer(UUID id) {
        Offer o = offerAsRecruiter(id);
        if (o.status != OfferStatus.DRAFT && o.status != OfferStatus.APPROVED) throw ApiException.conflict("OFFER_LOCKED", "Only drafts can be deleted");
        offers.delete(o);
    }

    /** HR or Org Admin approves the terms. */
    @Transactional
    OfferResponse approveOffer(UUID id) {
        Offer o = offerAsRecruiter(id);
        if (!CurrentUser.get().isHr()) throw ApiException.forbidden();
        if (o.status != OfferStatus.DRAFT) throw ApiException.conflict("NOT_DRAFT", "Only a draft offer can be approved");
        o.status = OfferStatus.APPROVED;
        o.approvedBy = CurrentUser.get().employeeId();
        audit.record("offer.approve", "offer", o.getId(), null);
        return view(o);
    }

    /** Makes the PDF letter, a decision token, and emails the candidate the accept / decline link. */
    @Transactional
    OfferResponse sendOffer(UUID id) {
        Offer o = offerAsRecruiter(id);
        if (o.status != OfferStatus.APPROVED) throw ApiException.conflict("NOT_APPROVED", "Approve the offer before sending it");
        if (!o.expiresAt.isAfter(Instant.now())) throw ApiException.unprocessable("EXPIRED", "Set an expiry date in the future");
        Application a = applications.findInOrg(o.applicationId).orElseThrow();
        Job j = jobs.findInOrg(a.jobId).orElseThrow();
        Candidate c = candidates.findById(a.candidateId).orElseThrow();
        String orgName = orgs.require(o.getOrgId()).getName();
        byte[] pdf = Pdf.letter(orgName, "Offer of employment", List.of(
                "Dear " + c.name() + ",",
                "We are pleased to offer you the position of " + o.positionTitle + " at " + orgName + ".",
                "Salary: " + o.currency + " " + o.salary.toPlainString() + " per month (gross).",
                "Contract: " + o.contractType.replace('_', ' ').toLowerCase() + ", starting " + o.startDate + "."
                        + (o.probationMonths > 0 ? " The first " + o.probationMonths + " months are a probation period." : ""),
                "This offer is open until " + WHEN.format(o.expiresAt) + " (Nairobi time). Please accept or decline using the link in"
                        + " the email that came with this letter.",
                "We look forward to working with you."));
        StoredFile f = files.storeGenerated(pdf, "offer-" + a.referenceNo + ".pdf", FileService.PDF);
        o.letterFileId = f.getId();
        String token = CareersSupport.newToken();
        o.decisionTokenHash = CareersSupport.hash(token);
        o.status = OfferStatus.SENT;
        o.sentAt = Instant.now();
        support.email(support.settings(), "OFFER", a, c, o.positionTitle, Map.of("offerLink", support.offerLink(token)), null);
        Stage offerStage = applicationService.stageMap(j).values().stream()
                .filter(s -> "Offer".equalsIgnoreCase(s.candidateLabel) && s.kind == StageKind.ACTIVE).findFirst().orElse(null);
        if (offerStage != null && !offerStage.getId().equals(a.stageId)) {
            applicationService.moveTo(a, j, offerStage, "Offer sent", null, SendEmail.NO);
        }
        audit.record("offer.send", "offer", o.getId(), null);
        return view(o);
    }

    @Transactional(readOnly = true)
    ResponseEntity<byte[]> letter(UUID id) {
        Offer o = offerAsRecruiter(id);
        if (o.letterFileId == null) throw ApiException.notFound("Offer letter");
        return files.download(files.require(o.letterFileId));
    }

    /**
     * Accepted offer to employee: employee record (manager = hiring manager), contract from the offer, CV and letter copied
     * to their documents, onboarding starts (employee-created event), portal invite on the start date, application Hired.
     */
    @Transactional
    ConvertResponse convert(UUID offerId, ConvertRequest r) {
        Offer o = offerAsRecruiter(offerId);
        if (!CurrentUser.get().isHr()) throw ApiException.forbidden();
        if (o.status != OfferStatus.ACCEPTED) throw ApiException.conflict("NOT_ACCEPTED", "Only an accepted offer can be converted");
        Application a = applications.findInOrg(o.applicationId).orElseThrow();
        if (a.employeeId != null) throw ApiException.conflict("ALREADY_CONVERTED", "This candidate is already an employee");
        Job j = jobs.findInOrg(a.jobId).orElseThrow();
        Candidate c = candidates.findById(a.candidateId).orElseThrow();
        Contract.Type type = Contract.Type.valueOf(o.contractType);
        if ((type == Contract.Type.FIXED_TERM || type == Contract.Type.CONSULTANT) && r.contractEndDate() == null) {
            throw ApiException.unprocessable("END_DATE_REQUIRED", "A fixed-term contract needs an end date");
        }
        UUID employeeId = c.employeeId != null ? c.employeeId : employees.createForHire(c.firstName, c.lastName,
                r.workEmail() != null && !r.workEmail().isBlank() ? r.workEmail() : c.email, c.email, c.phone, o.startDate,
                r.departmentId() != null ? r.departmentId() : j.departmentId, o.positionId != null ? o.positionId : j.positionId,
                r.managerId() != null ? r.managerId() : j.hiringManagerId, r.locationId());
        contracts.createForHire(employeeId, type, o.startDate, r.contractEndDate(), o.probationMonths, o.salary, o.currency);
        for (AppFile f : appFiles.findByApplicationId(a.getId())) {
            if ("cv".equals(f.kind)) documents.attachFile(employeeId, Category.OTHER, "CV (" + a.referenceNo + ")", copy(f.fileId));
        }
        if (o.letterFileId != null) documents.attachFile(employeeId, Category.OFFER_LETTER, "Offer letter", copy(o.letterFileId));

        a.employeeId = employeeId;
        c.employeeId = employeeId;
        a.inviteOn = o.startDate;
        applications.saveAndFlush(a);
        applicationService.moveTo(a, j, applicationService.stageOfKind(j, StageKind.HIRED), "Offer accepted", null, SendEmail.NO);
        j.filledCount++;
        boolean filled = j.filledCount >= j.openings;
        if (filled) {
            inbox.task(NewTask.forRole("HR", TaskType.FOLLOWUP, "All openings filled for " + j.title + ": close the job?",
                    "/recruitment/jobs/" + j.getId(), "job", j.getId(), null));
        }
        audit.record("offer.convert", "offer", o.getId(), employeeId.toString());
        return new ConvertResponse(employeeId, a.inviteOn, filled);
    }

    // ---------- Helpers ----------

    private UUID copy(UUID fileId) {
        StoredFile f = files.require(fileId);
        return files.storeGenerated(files.read(f), f.getFilename(), f.getMime()).getId();
    }

    private Interview interview(UUID id) {
        return interviews.findById(id).filter(i -> i.getOrgId().equals(CurrentUser.get().orgId()))
                .orElseThrow(() -> ApiException.notFound("Interview"));
    }

    private boolean canSee(Interview i) {
        try {
            access.application(i.applicationId);
            return true;
        } catch (ApiException e) {
            return false;
        }
    }

    private Offer offerAsRecruiter(UUID id) {
        Offer o = offers.findById(id).filter(x -> x.getOrgId().equals(CurrentUser.get().orgId()))
                .orElseThrow(() -> ApiException.notFound("Offer"));
        access.applicationAsRecruiter(o.applicationId);
        return o;
    }

    private void setPanel(Interview i, List<UUID> panel) {
        panelists.deleteByInterviewId(i.getId());
        panelists.flush();
        Set<UUID> ids = new LinkedHashSet<>(panel);
        if (ids.isEmpty()) throw ApiException.unprocessable("PANEL_REQUIRED", "Add at least one panel member");
        if (applicationService.names(new ArrayList<>(ids)).size() != ids.size()) throw ApiException.notFound("Panel member");
        for (UUID e : ids) {
            Panelist p = new Panelist();
            p.interviewId = i.getId();
            p.employeeId = e;
            panelists.save(p);
        }
    }

    private void tellPanel(Interview i, Access.Seen seen, String prefix) {
        List<UUID> ids = panelists.findByInterviewId(i.getId()).stream().map(p -> p.employeeId).toList();
        inbox.notify(ids, Event.INTERVIEW, prefix + seen.job().title + " (" + i.round + "), " + WHEN.format(i.startsAt), null,
                "/recruitment/interviews/" + i.getId());
    }

    void emailCandidate(Interview i, Access.Seen seen, String template) {
        Candidate c = candidates.findById(seen.application().candidateId).orElseThrow();
        support.email(support.settings(), template, seen.application(), c, seen.job().title, Map.of(
                "interviewDetails", details(i),
                "calendarLink", org.springframework.web.servlet.support.ServletUriComponentsBuilder.fromCurrentContextPath()
                        .path("/public/v1/interviews/" + i.getId() + ".ics").toUriString()), null);
    }

    static String details(Interview i) {
        StringBuilder sb = new StringBuilder(i.round + "\n" + WHEN.format(i.startsAt) + " (Nairobi time), " + i.durationMin + " minutes\n");
        switch (i.mode) {
            case "ONSITE" -> sb.append("In person").append(i.venue == null ? "" : " at " + i.venue);
            case "VIDEO" -> sb.append("Video call").append(i.meetingUrl == null ? "" : ": " + i.meetingUrl);
            default -> sb.append("Phone call");
        }
        return sb.toString();
    }

    private InterviewResponse view(Interview i) {
        Application a = applications.findInOrg(i.applicationId).orElseThrow();
        Job j = jobs.findInOrg(a.jobId).orElseThrow();
        Candidate c = candidates.findById(a.candidateId).orElseThrow();
        List<Panelist> panel = panelists.findByInterviewId(i.getId());
        Set<UUID> submitted = new HashSet<>();
        scorecards.findByInterviewId(i.getId()).stream().filter(s -> s.submittedAt != null).forEach(s -> submitted.add(s.employeeId));
        Map<UUID, String> names = applicationService.names(panel.stream().map(p -> p.employeeId).toList());
        UUID me = CurrentUser.get().employeeId();
        return new InterviewResponse(i.getId(), a.getId(), c.name(), j.getId(), j.title, i.round, i.startsAt, i.durationMin, i.mode,
                i.venue, i.meetingUrl, i.status,
                panel.stream().map(p -> new PanelistView(p.employeeId, names.get(p.employeeId), submitted.contains(p.employeeId))).toList(),
                support.scorecardCriteria(support.settings()), me != null && submitted.contains(me));
    }

    private OfferResponse view(Offer o) {
        Application a = applications.findInOrg(o.applicationId).orElseThrow();
        Job j = jobs.findInOrg(a.jobId).orElseThrow();
        Candidate c = candidates.findById(a.candidateId).orElseThrow();
        if (o.status == OfferStatus.SENT && o.expiresAt.isBefore(Instant.now())) o.status = OfferStatus.EXPIRED;
        return new OfferResponse(o.getId(), a.getId(), c.name(), j.title, o.positionId, o.positionTitle, o.salary, o.currency, o.startDate,
                o.contractType, o.probationMonths, o.expiresAt, o.status, o.letterFileId, o.sentAt, o.decidedAt);
    }

    private static void fill(Offer o, OfferRequest r) {
        o.positionId = r.positionId();
        o.positionTitle = r.positionTitle();
        o.salary = r.salary();
        o.currency = r.currency() == null ? "KES" : r.currency();
        o.startDate = r.startDate();
        o.contractType = r.contractType();
        o.probationMonths = r.probationMonths();
        o.expiresAt = r.expiresAt();
        if (r.startDate().isBefore(LocalDate.now(ApplicationService.NAIROBI))) {
            throw ApiException.unprocessable("START_IN_PAST", "The start date can't be in the past");
        }
    }

    private static Map<String, Integer> ratings(Scorecard s) {
        return Json.read(s.ratings, new TypeReference<Map<String, Integer>>() {
        });
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
