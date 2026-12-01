package com.ndai.staff.review;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ndai.staff.attendance.AttendanceTotals;
import com.ndai.staff.audit.AuditService;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.Json;
import com.ndai.staff.common.Pdf;
import com.ndai.staff.discipline.DisciplineService;
import com.ndai.staff.documents.DocumentService;
import com.ndai.staff.documents.EmployeeDocument;
import com.ndai.staff.employee.Employee;
import com.ndai.staff.employee.EmployeeRepository;
import com.ndai.staff.employee.EmployeeService;
import com.ndai.staff.employee.EmployeeStatus;
import com.ndai.staff.inbox.Event;
import com.ndai.staff.inbox.InboxService;
import com.ndai.staff.inbox.InboxService.NewTask;
import com.ndai.staff.inbox.TaskType;
import com.ndai.staff.leave.LeaveBalances;
import com.ndai.staff.org.Organization;
import com.ndai.staff.org.OrganizationRepository;
import com.ndai.staff.review.ReviewRecords.Action;
import com.ndai.staff.review.ReviewRecords.ActionRepo;
import com.ndai.staff.review.ReviewRecords.Cycle;
import com.ndai.staff.review.ReviewRecords.CycleRepo;
import com.ndai.staff.review.ReviewRecords.Effect;
import com.ndai.staff.review.ReviewRecords.EffectRepo;
import com.ndai.staff.review.ReviewRecords.Review;
import com.ndai.staff.review.ReviewRecords.ReviewRepo;
import com.ndai.staff.review.ReviewRecords.Signature;
import com.ndai.staff.review.ReviewRecords.SignatureRepo;
import com.ndai.staff.review.ReviewRecords.Template;
import com.ndai.staff.review.ReviewRecords.TemplateRepo;
import com.ndai.staff.review.ReviewRules.Definition;
import com.ndai.staff.review.ReviewRules.Inputs;
import com.ndai.staff.review.ReviewRules.Result;
import com.ndai.staff.security.CurrentUser;
import com.ndai.staff.security.Role;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Templates, cycles, reviews, sign-off and the payroll gate (spec 7). */
@Service
public class ReviewService {

    // ---------- DTOs ----------
    record TemplateInput(@NotBlank @Size(max = 120) String name, List<UUID> departmentIds, @NotNull Definition definition,
                         Boolean active) {
    }

    record TemplateResponse(UUID id, UUID familyId, int version, String name, List<UUID> departmentIds,
                            Definition definition, boolean active, boolean used, List<String> warnings) {
    }

    record TestInput(@NotNull Inputs inputs, Map<String, Integer> scores) {
    }

    record CycleInput(@NotBlank @Size(max = 120) String name,
                      @NotNull @Pattern(regexp = "MONTHLY|QUARTERLY|PROBATION|ANNUAL") String type,
                      @NotNull LocalDate periodStart, @NotNull LocalDate periodEnd, @NotNull UUID templateId,
                      @NotEmpty List<UUID> departmentIds, LocalDate dueDate, LocalDate signoffDueDate, Boolean calibration) {
    }

    record CycleResponse(UUID id, String name, String type, LocalDate periodStart, LocalDate periodEnd, UUID templateId,
                         List<UUID> departmentIds, LocalDate dueDate, LocalDate signoffDueDate, String status,
                         boolean calibration, Map<String, Long> statusCounts) {
    }

    record ActionInput(@NotBlank @Size(max = 1000) String text, UUID ownerId, LocalDate dueDate) {
    }

    /** Send only what changes. actions replaces the list. */
    record ReviewPatch(Map<String, Integer> scores, @Size(max = 10000) String managerComments, LocalDate followUpDate,
                       List<@Valid ActionInput> actions) {
    }

    record OverrideInput(@NotNull @DecimalMin("0") BigDecimal expectedDays, @NotNull @DecimalMin("0") BigDecimal presentDays,
                         @NotNull @Min(0) Integer absentWithNotice, @NotNull @Min(0) Integer absentNoNotice,
                         @Size(max = 500) String reason) {
    }

    record SelfAssessmentInput(Map<String, Integer> scores, @Size(max = 10000) String comments) {
    }

    record CommentInput(@Size(max = 2000) String comment) {
    }

    record SignInput(@NotBlank @Size(max = 200) String typedName, @AssertTrue(message = "You must agree to sign") boolean consent) {
    }

    record ActionPatch(@NotNull Boolean done) {
    }

    record ActionResponse(UUID id, String text, UUID ownerId, LocalDate dueDate, Instant doneAt) {
    }

    record SignatureResponse(UUID signerId, String role, String typedName, Instant signedAt, Instant voidedAt) {
    }

    record Permissions(boolean canEdit, boolean canSubmit, boolean canCalibrate, boolean canShare, boolean canAcknowledge,
                       boolean canSign, boolean canReopen, boolean canClose, boolean canSelfAssess) {
    }

    /** What a caller sees depends on who they are (RV-13, D-14): absent fields are hidden, not empty. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ReviewResponse(UUID id, UUID cycleId, UUID employeeId, String employeeName, UUID reviewerId, String status,
                          String source, Inputs inputs, BigDecimal attendancePct, Boolean attendanceProvisional,
                          String attendanceOverrideReason, Map<String, Integer> scores, Integer attendanceScore,
                          Integer finalScore, String rating, String outcome, List<String> flags, String managerComments,
                          String employeeComments, String disputeComment, LocalDate followUpDate,
                          List<ActionResponse> actions, List<SignatureResponse> signatures, Map<String, Object> selfAssessment,
                          Boolean offlineSigned, Boolean attendanceChanged, Permissions permissions) {
    }

    record GateRow(UUID employeeId, String employeeName, String reviewStatus, boolean attendanceClosed, boolean clear,
                   BigDecimal expectedDays, BigDecimal presentDays, BigDecimal unpaidDays) {
    }

    record Gate(String period, List<GateRow> rows, List<GateRow> notCovered) {
    }

    static final Set<String> SIGNED_OR_CLOSED = Set.of("SIGNED", "CLOSED");
    private static final Set<String> BEFORE_SHARED = Set.of("DRAFT", "SUBMITTED", "HR_REVIEWED");

    final TemplateRepo templates;
    final CycleRepo cycles;
    final ReviewRepo reviews;
    final ActionRepo actions;
    private final SignatureRepo signatures;
    private final EffectRepo effects;
    final EmployeeService employeeService;
    final EmployeeRepository employees;
    private final AttendanceTotals attendance;
    private final DisciplineService discipline;
    private final InboxService inbox;
    private final DocumentService documents;
    final OrganizationRepository orgs;
    final AuditService audit;
    private final LeaveBalances leave;

    ReviewService(TemplateRepo templates, CycleRepo cycles, ReviewRepo reviews, ActionRepo actions, SignatureRepo signatures,
                  EffectRepo effects, EmployeeService employeeService, EmployeeRepository employees,
                  AttendanceTotals attendance, DisciplineService discipline, InboxService inbox, DocumentService documents,
                  OrganizationRepository orgs, AuditService audit, LeaveBalances leave) {
        this.templates = templates;
        this.cycles = cycles;
        this.reviews = reviews;
        this.actions = actions;
        this.signatures = signatures;
        this.effects = effects;
        this.employeeService = employeeService;
        this.employees = employees;
        this.attendance = attendance;
        this.discipline = discipline;
        this.inbox = inbox;
        this.documents = documents;
        this.orgs = orgs;
        this.audit = audit;
        this.leave = leave;
    }

    /** AT-22: a correction changed a closed month; reviews using it are flagged. */
    @org.springframework.context.event.EventListener
    public void onAttendanceCorrected(com.ndai.staff.attendance.AttendanceCapture.Corrected event) {
        LocalDate from = event.period().atDay(1), to = event.period().atEndOfMonth();
        List<UUID> cycleIds = cycles.findOverlapping(from, to).stream().map(Cycle::getId).toList();
        reviews.findByCycleIdIn(cycleIds).stream().filter(r -> r.employeeId.equals(event.employeeId()))
                .forEach(r -> r.attendanceChanged = true);
    }

    /** The Tech template (spec 7.2), seeded at signup. */
    public void seedTech(UUID orgId) {
        Template t = new Template();
        t.assignOrg(orgId);
        t.familyId = UUID.randomUUID();
        t.version = 1;
        t.name = "Tech monthly review";
        t.definition = Json.write(ReviewRules.techTemplate());
        templates.save(t);
    }

    // ---------- Templates ----------

    @Transactional(readOnly = true)
    List<TemplateResponse> listTemplates() {
        return templates.findAllByOrderByNameAscVersionDesc().stream().map(t -> templateResponse(t, List.of())).toList();
    }

    @Transactional(readOnly = true)
    TemplateResponse getTemplate(UUID id) {
        return templateResponse(template(id), List.of());
    }

    @Transactional
    TemplateResponse createTemplate(TemplateInput in) {
        validate(in.definition());
        Template t = new Template();
        t.familyId = UUID.randomUUID();
        t.version = 1;
        apply(t, in);
        templates.save(t);
        audit.record("review_template.create", "review_template", t.getId(), t.name);
        return templateResponse(t, List.of());
    }

    /** RV-07: a template a cycle has used is immutable; saving makes the next version. */
    @Transactional
    TemplateResponse updateTemplate(UUID id, TemplateInput in) {
        validate(in.definition());
        Template old = template(id);
        if (!old.used) {
            apply(old, in);
            audit.record("review_template.update", "review_template", old.getId(), old.name);
            return templateResponse(old, List.of());
        }
        Template next = new Template();
        next.familyId = old.familyId;
        next.version = templates.maxVersion(old.familyId) + 1;
        apply(next, in);
        old.active = false;
        templates.save(next);
        audit.record("review_template.version", "review_template", next.getId(), "v" + next.version);
        return templateResponse(next, List.of("This template is in use, so version " + next.version + " was created. Existing reviews keep theirs."));
    }

    /** Try a template with sample numbers before saving (the builder's "test" panel). */
    Result testTemplate(UUID id, TestInput in) {
        return ReviewRules.compute(definition(template(id)), in.inputs(), in.scores());
    }

    // ---------- Cycles ----------

    @Transactional(readOnly = true)
    List<CycleResponse> listCycles() {
        CurrentUser u = CurrentUser.get();
        List<Cycle> all = cycles.findAllByOrderByPeriodStartDesc();
        if (!u.isHr() && !u.has(Role.FINANCE) && !u.has(Role.MANAGER)) {
            Set<UUID> mine = reviews.findByEmployeeIdOrderByCreatedAtDesc(u.requireEmployeeId()).stream()
                    .map(r -> r.cycleId).collect(Collectors.toSet());
            all = all.stream().filter(c -> mine.contains(c.getId())).toList();
        }
        return all.stream().map(c -> cycleResponse(c, false)).toList();
    }

    @Transactional(readOnly = true)
    CycleResponse getCycle(UUID id) {
        return cycleResponse(cycle(id), true);
    }

    @Transactional
    CycleResponse createCycle(CycleInput in) {
        if (in.periodEnd().isBefore(in.periodStart())) throw ApiException.badRequest("periodEnd is before periodStart");
        Template t = template(in.templateId());
        if (!t.active) throw ApiException.badRequest("That template version is retired; use the latest version");
        Cycle c = new Cycle();
        applyCycle(c, in, t);
        c.calibration = in.calibration() != null ? in.calibration() : orgs.require(CurrentUser.get().orgId()).isReviewCalibration();
        cycles.save(c);
        audit.record("review_cycle.create", "review_cycle", c.getId(), c.name);
        return cycleResponse(c, false);
    }

    @Transactional
    CycleResponse patchCycle(UUID id, CycleInput in) {
        Cycle c = cycle(id);
        if (!"DRAFT".equals(c.status)) throw ApiException.conflict("INVALID_TRANSITION", "Only a draft cycle can be edited");
        applyCycle(c, in, template(in.templateId()));
        if (in.calibration() != null) c.calibration = in.calibration();
        return cycleResponse(c, false);
    }

    /**
     * RV-09: one review per eligible person (in the departments, employed on the last day, not onboarding).
     * RV-10: the reviewer is the manager; nobody reviews themselves; no manager goes to HR.
     */
    @Transactional
    CycleResponse openCycle(UUID id) {
        Cycle c = cycle(id);
        if (!"DRAFT".equals(c.status)) throw ApiException.conflict("INVALID_TRANSITION", "This cycle is already open");
        for (Cycle other : cycles.findOverlapping(c.periodStart, c.periodEnd)) {
            if (other.type.equals(c.type) && other.departments().stream().anyMatch(c.departments()::contains)) {
                throw ApiException.conflict("DUPLICATE", "A " + c.type.toLowerCase() + " cycle already covers this period for one of these departments");
            }
        }
        Template t = template(c.templateId);
        t.used = true;
        List<Employee> eligible = employees.findByStatusNotOrderByFirstName(EmployeeStatus.EXITED).stream()
                .filter(e -> e.getDepartmentId() != null && c.departments().contains(e.getDepartmentId()))
                .filter(e -> e.getStatus() != EmployeeStatus.ONBOARDING && e.employedOn(c.periodEnd))
                .toList();
        Map<UUID, AttendanceTotals.Totals> totals = attendance.forRange(eligible, c.periodStart, c.periodEnd);
        Definition def = definition(t);
        for (Employee e : eligible) {
            Review r = new Review();
            r.cycleId = c.getId();
            r.employeeId = e.getId();
            r.reviewerId = e.getManagerId() != null && !e.getManagerId().equals(e.getId()) ? e.getManagerId() : null;
            r.templateId = t.getId();
            setSystemInputs(r, totals.get(e.getId()), def);
            recompute(r, def);
            reviews.save(r);
            NewTask task = r.reviewerId != null
                    ? NewTask.forPerson(r.reviewerId, TaskType.REVIEW, "Score " + e.displayName() + " for " + c.name, "/reviews/" + r.getId(), "review", r.getId(), e.getId())
                    : NewTask.forRole("HR", TaskType.REVIEW, "Score " + e.displayName() + " for " + c.name, "/reviews/" + r.getId(), "review", r.getId(), e.getId());
            inbox.task(task.due(c.dueDate));
        }
        c.status = "OPEN";
        audit.record("review_cycle.open", "review_cycle", c.getId(), eligible.size() + " reviews");
        return cycleResponse(c, true);
    }

    @Transactional
    CycleResponse closeCycle(UUID id) {
        Cycle c = cycle(id);
        if (!"OPEN".equals(c.status)) throw ApiException.conflict("INVALID_TRANSITION", "Only an open cycle can be closed");
        c.status = "CLOSED";
        audit.record("review_cycle.close", "review_cycle", c.getId(), null);
        return cycleResponse(c, true);
    }

    @Transactional(readOnly = true)
    List<ReviewResponse> cycleReviews(UUID cycleId) {
        Cycle c = cycle(cycleId);
        CurrentUser u = CurrentUser.get();
        List<Review> list = reviews.findByCycleId(c.getId());
        Map<UUID, Employee> people = people(list);
        return list.stream().filter(r -> view(r, people.get(r.employeeId), u) != View.NONE)
                .map(r -> response(r, people.get(r.employeeId), u, false)).toList();
    }

    // ---------- One review ----------

    @Transactional(readOnly = true)
    ReviewResponse get(UUID id) {
        CurrentUser u = CurrentUser.get();
        Review r = visible(id);
        return response(r, employeeService.require(r.employeeId), u, true);
    }

    @Transactional
    ReviewResponse patch(UUID id, ReviewPatch p) {
        Review r = editable(id);
        Definition def = definition(template(r.templateId));
        if (p.scores() != null) {
            Map<String, Integer> scores = scores(r);
            Set<String> manual = def.criteria().stream().filter(c -> !c.auto()).map(ReviewRules.Criterion::key).collect(Collectors.toSet());
            for (var e : p.scores().entrySet()) {
                if (!manual.contains(e.getKey())) throw ApiException.badRequest("Unknown or automatic criterion " + e.getKey());
                if (e.getValue() != null && (e.getValue() < 1 || e.getValue() > 5)) throw ApiException.badRequest("Scores are whole numbers 1 to 5");
                if (e.getValue() == null) scores.remove(e.getKey());
                else scores.put(e.getKey(), e.getValue());
            }
            r.scores = Json.write(scores);
        }
        if (p.managerComments() != null) r.managerComments = p.managerComments();
        if (p.followUpDate() != null) r.followUpDate = p.followUpDate();
        if (p.actions() != null) replaceActions(r, p.actions());
        refreshAndRecompute(r, def);
        audit.record("review.update", "review", r.getId(), null);
        return response(r, employeeService.require(r.employeeId), CurrentUser.get(), true);
    }

    /** RV-20: system_with_override needs a reason of 5+ characters; upload sources may set the numbers directly. */
    @Transactional
    ReviewResponse overrideAttendance(UUID id, OverrideInput in) {
        Review r = editable(id);
        Definition def = definition(template(r.templateId));
        if ("SYSTEM".equals(def.attendanceSource())) throw ApiException.conflict("INVALID_TRANSITION", "This template takes attendance from the system only");
        if ("SYSTEM_WITH_OVERRIDE".equals(def.attendanceSource()) && (in.reason() == null || in.reason().trim().length() < 5)) {
            throw ApiException.badRequest("Give a reason of at least 5 characters for the override");
        }
        if (in.presentDays().compareTo(in.expectedDays()) > 0) throw ApiException.badRequest("Days present can't exceed expected days");
        r.inputs = Json.write(new Inputs(in.expectedDays(), in.presentDays(), in.absentWithNotice(), in.absentNoNotice()));
        r.attendanceOverrideReason = in.reason() == null ? null : in.reason().trim();
        r.attendanceProvisional = false;
        recompute(r, def);
        audit.record("review.attendance_override", "review", r.getId(), r.attendanceOverrideReason);
        return response(r, employeeService.require(r.employeeId), CurrentUser.get(), true);
    }

    @Transactional
    ReviewResponse selfAssessment(UUID id, SelfAssessmentInput in) {
        CurrentUser u = CurrentUser.get();
        Review r = visible(id);
        if (!u.isSelf(r.employeeId)) throw ApiException.forbidden();
        if (!"DRAFT".equals(r.status)) throw ApiException.conflict("REVIEW_LOCKED", "Self-assessment closes when the review is submitted");
        Map<String, Object> sa = new LinkedHashMap<>();
        sa.put("scores", in.scores() == null ? Map.of() : in.scores());
        sa.put("comments", in.comments());
        r.selfAssessment = Json.write(sa);
        r.updatedAt = Instant.now();
        return response(r, employeeService.require(r.employeeId), u, true);
    }

    /** RV-12: needs a final score; scores are locked afterwards unless HR reopens. */
    @Transactional
    ReviewResponse submit(UUID id) {
        Review r = editable(id);
        refreshAndRecompute(r, definition(template(r.templateId)));
        if (r.finalScore == null) throw ApiException.unprocessable("REVIEW_INCOMPLETE", "Score every criterion first");
        r.status = "SUBMITTED";
        inbox.completeTasks("review", r.getId(), TaskType.REVIEW);
        Cycle c = cycle(r.cycleId);
        if (c.calibration) {
            inbox.task(NewTask.forRole("HR", TaskType.REVIEW, "Calibrate review for " + name(r), "/reviews/" + r.getId(), "review", r.getId(), r.employeeId));
        }
        return transitioned(r, "review.submit");
    }

    @Transactional
    ReviewResponse calibrate(UUID id, String comment) {
        CurrentUser u = CurrentUser.get();
        Review r = visible(id);
        if (u.isSelf(r.employeeId)) throw ApiException.selfAction();
        if (!"SUBMITTED".equals(r.status) || !cycle(r.cycleId).calibration) throw ApiException.conflict("INVALID_TRANSITION", "Nothing to calibrate");
        r.status = "HR_REVIEWED";
        inbox.completeTasks("review", r.getId(), TaskType.REVIEW);
        return transitioned(r, "review.calibrate");
    }

    /** The employee sees scores, rating, comments and actions from here on. */
    @Transactional
    ReviewResponse share(UUID id) {
        CurrentUser u = CurrentUser.get();
        Review r = visible(id);
        if (!canScore(r, u)) throw ApiException.forbidden();
        boolean calibration = cycle(r.cycleId).calibration;
        if (!(calibration ? "HR_REVIEWED" : "SUBMITTED").equals(r.status)) {
            throw ApiException.conflict("INVALID_TRANSITION", calibration ? "HR calibrates before sharing" : "Submit before sharing");
        }
        r.status = "SHARED";
        inbox.notify(r.employeeId, Event.REVIEW_SHARED, "Your performance review is ready", null, "/reviews/" + r.getId());
        inbox.task(NewTask.forPerson(r.employeeId, TaskType.REVIEW, "Read and sign your performance review", "/reviews/" + r.getId(),
                "review_sign", r.getId(), null).due(cycle(r.cycleId).signoffDueDate));
        return transitioned(r, "review.share");
    }

    @Transactional
    ReviewResponse acknowledge(UUID id) {
        Review r = own(id);
        if (!"SHARED".equals(r.status)) throw ApiException.conflict("INVALID_TRANSITION", "Nothing to acknowledge");
        r.status = "ACKNOWLEDGED";
        return transitioned(r, "review.acknowledge");
    }

    /** RV-14: 10+ characters; goes to HR, who upholds or reopens. */
    @Transactional
    ReviewResponse dispute(UUID id, String comment) {
        Review r = own(id);
        if (!"SHARED".equals(r.status) && !"ACKNOWLEDGED".equals(r.status)) throw ApiException.conflict("INVALID_TRANSITION", "Only a shared review can be disputed");
        if (comment == null || comment.trim().length() < 10) throw ApiException.badRequest("Explain the dispute in at least 10 characters");
        r.status = "DISPUTED";
        r.disputeComment = comment.trim();
        inbox.task(NewTask.forRole("HR", TaskType.REVIEW, "Review disputed by " + name(r), "/reviews/" + r.getId(), "review", r.getId(), r.employeeId));
        if (r.reviewerId != null) inbox.notify(r.reviewerId, Event.REVIEW_DISPUTED, "A review you wrote was disputed", null, "/reviews/" + r.getId());
        return transitioned(r, "review.dispute");
    }

    @Transactional
    ReviewResponse uphold(UUID id) {
        Review r = hrAction(id);
        if (!"DISPUTED".equals(r.status)) throw ApiException.conflict("INVALID_TRANSITION", "Only a disputed review can be upheld");
        r.status = "ACKNOWLEDGED";
        inbox.completeTasks("review", r.getId(), TaskType.REVIEW);
        return transitioned(r, "review.uphold");
    }

    /** Back to draft; any signatures are voided and the fact recorded (RV-16). */
    @Transactional
    ReviewResponse reopen(UUID id) {
        Review r = hrAction(id);
        if ("CLOSED".equals(r.status) || "DRAFT".equals(r.status)) throw ApiException.conflict("INVALID_TRANSITION", "This review can't be reopened");
        int voided = voidSignatures(r);
        r.status = "DRAFT";
        r.offlineSigned = false;
        inbox.completeTasks("review", r.getId(), TaskType.REVIEW);
        inbox.completeTasks("review_sign", r.getId());
        audit.record("review.signatures_voided", "review", r.getId(), voided + " voided");
        return transitioned(r, "review.reopen");
    }

    /** RV-15: typed full name and consent; stores time, IP, user agent and a content hash. Two signatures sign it. */
    @Transactional
    ReviewResponse sign(UUID id, SignInput in, String ip, String userAgent) {
        CurrentUser u = CurrentUser.get();
        Review r = visible(id);
        if (!"SHARED".equals(r.status) && !"ACKNOWLEDGED".equals(r.status)) throw ApiException.conflict("INVALID_TRANSITION", "Not ready to sign");
        String role = u.isSelf(r.employeeId) ? "EMPLOYEE" : isReviewer(r, u) ? "REVIEWER" : null;
        if (role == null) throw ApiException.forbidden();
        Employee signer = employeeService.require(u.requireEmployeeId());
        String typed = in.typedName().trim().replaceAll("\\s+", " ");
        boolean matches = typed.equalsIgnoreCase(signer.fullName())
                || typed.equalsIgnoreCase(signer.getFirstName() + " " + signer.getLastName());
        if (!matches) throw ApiException.unprocessable("SIGNATURE_NAME_MISMATCH", "Type your full name exactly as it appears on your profile");
        List<Signature> current = signatures.findByReviewIdOrderBySignedAt(r.getId()).stream().filter(s -> s.voidedAt == null).toList();
        if (current.stream().anyMatch(s -> s.role.equals(role))) throw ApiException.conflict("ALREADY_DECIDED", "Already signed");
        Signature s = new Signature();
        s.reviewId = r.getId();
        s.signerId = signer.getId();
        s.role = role;
        s.typedName = typed;
        s.ip = ip;
        s.userAgent = userAgent == null ? null : userAgent.substring(0, Math.min(255, userAgent.length()));
        s.contentHash = contentHash(r);
        signatures.save(s);
        r.contentHash = s.contentHash;
        if ("EMPLOYEE".equals(role)) {
            if ("SHARED".equals(r.status)) r.status = "ACKNOWLEDGED";
            inbox.completeTasks("review_sign", r.getId());
        }
        if (current.size() + 1 >= 2) {
            r.status = "SIGNED";
            List<UUID> people = new ArrayList<>(List.of(r.employeeId));
            if (r.reviewerId != null) people.add(r.reviewerId);
            inbox.notify(people, Event.REVIEW_SIGNED, "A performance review has been signed by both parties", null, "/reviews/" + r.getId());
            inbox.task(NewTask.forRole("HR", TaskType.REVIEW, "Close signed review for " + name(r), "/reviews/" + r.getId(), "review", r.getId(), r.employeeId));
        }
        return transitioned(r, "review.sign");
    }

    /**
     * RV-17: runs band and flag actions (D-07), stores the PDF, creates the follow-up task.
     * Re-checks the content hash (RV-16) and refuses provisional attendance (RV-20).
     */
    @Transactional
    ReviewResponse close(UUID id) {
        Review r = hrAction(id);
        if (!"SIGNED".equals(r.status)) throw ApiException.conflict("INVALID_TRANSITION", "Only a signed review can be closed");
        Definition def = definition(template(r.templateId));
        if (!"UPLOAD".equals(def.attendanceSource()) && r.attendanceOverrideReason == null) {
            Cycle c = cycle(r.cycleId);
            AttendanceTotals.Totals t = attendance.forRange(List.of(employeeService.require(r.employeeId)), c.periodStart, c.periodEnd).get(r.employeeId);
            if (!t.closed()) throw ApiException.conflict("MONTH_NOT_CLOSED", "Close the attendance month before closing this review");
        }
        String hash = contentHash(r);
        boolean tampered = signatures.findByReviewIdOrderBySignedAt(r.getId()).stream()
                .anyMatch(s -> s.voidedAt == null && !s.contentHash.equals(hash));
        if (tampered) throw ApiException.conflict("REVIEW_LOCKED", "The review changed after it was signed. Reopen it and sign again");
        Result result = ReviewRules.compute(def, inputs(r), scores(r));
        runEffects(r, result);
        storePdf(r, def);
        followUpTask(r);
        r.status = "CLOSED";
        inbox.completeTasks("review", r.getId());
        return transitioned(r, "review.close");
    }

    /** RV-19: ticking an agreed action doesn't void signatures. Reviewer or the employee. */
    @Transactional
    ActionResponse patchAction(UUID reviewId, UUID actionId, boolean done) {
        CurrentUser u = CurrentUser.get();
        Review r = visible(reviewId);
        if (!u.isSelf(r.employeeId) && !canScore(r, u)) throw ApiException.forbidden();
        Action a = actions.findById(actionId).filter(x -> x.reviewId.equals(r.getId())).orElseThrow(() -> ApiException.notFound("Action"));
        a.doneAt = done ? Instant.now() : null;
        return new ActionResponse(a.getId(), a.text, a.ownerId, a.dueDate, a.doneAt);
    }

    @Transactional(readOnly = true)
    ResponseEntity<byte[]> pdf(UUID id) {
        CurrentUser u = CurrentUser.get();
        Review r = visible(id);
        if (view(r, employeeService.require(r.employeeId), u) == View.STATUS
                || (u.isSelf(r.employeeId) && BEFORE_SHARED.contains(r.status))) throw ApiException.notFound("Review");
        byte[] bytes = renderPdf(r, definition(template(r.templateId)));
        return ResponseEntity.ok().header("Content-Disposition", "attachment; filename=\"review.pdf\"")
                .header("Cache-Control", "no-store").contentType(org.springframework.http.MediaType.APPLICATION_PDF).body(bytes);
    }

    // ---------- Payroll gate ----------

    /** RV-34 / D-08 / D-09: clear = signed or closed review plus a closed attendance month. Finance sees no scores. */
    @Transactional(readOnly = true)
    Gate payrollGate(YearMonth period) {
        LocalDate from = period.atDay(1), to = period.atEndOfMonth();
        List<Employee> people = employees.findAll().stream()
                .filter(e -> e.getStatus() != EmployeeStatus.ONBOARDING)
                .filter(e -> !e.getStartDate().isAfter(to) && (e.getLastWorkingDay() == null || !e.getLastWorkingDay().isBefore(from)))
                .toList();
        List<Cycle> overlapping = cycles.findOverlapping(from, to);
        Map<UUID, Review> byEmployee = new LinkedHashMap<>();
        reviews.findByCycleIdIn(overlapping.stream().map(Cycle::getId).toList()).forEach(r -> byEmployee.merge(r.employeeId, r,
                (a, b) -> a.createdAt.isAfter(b.createdAt) ? a : b));
        return gate(period.toString(), people, byEmployee, from, to);
    }

    @Transactional(readOnly = true)
    Gate payrollGateForCycle(UUID cycleId) {
        Cycle c = cycle(cycleId);
        List<Review> list = reviews.findByCycleId(c.getId());
        Map<UUID, Review> byEmployee = list.stream().collect(Collectors.toMap(r -> r.employeeId, r -> r, (a, b) -> a, LinkedHashMap::new));
        return gate(c.name, employees.findByIdIn(byEmployee.keySet()), byEmployee, c.periodStart, c.periodEnd);
    }

    private Gate gate(String label, List<Employee> people, Map<UUID, Review> byEmployee, LocalDate from, LocalDate to) {
        Map<UUID, AttendanceTotals.Totals> totals = attendance.forRange(people, from, to);
        List<GateRow> rows = new ArrayList<>(), notCovered = new ArrayList<>();
        for (Employee e : people) {
            AttendanceTotals.Totals t = totals.get(e.getId());
            Review r = byEmployee.get(e.getId());
            GateRow row = new GateRow(e.getId(), e.displayName(), r == null ? null : r.status, t.closed(),
                    r != null && SIGNED_OR_CLOSED.contains(r.status) && t.closed(), t.expectedDays(), t.presentDays(),
                    leave.unpaidDays(e.getId(), from, to));
            (r == null ? notCovered : rows).add(row);
        }
        return new Gate(label, rows, notCovered);
    }

    // ---------- Used by the import ----------

    Definition definition(Template t) {
        return Json.read(t.definition, Definition.class);
    }

    Template template(UUID id) {
        return templates.findInOrg(id).orElseThrow(() -> ApiException.notFound("Review template"));
    }

    Cycle cycle(UUID id) {
        return cycles.findInOrg(id).orElseThrow(() -> ApiException.notFound("Review cycle"));
    }

    /** May this caller score this review? Reviewer, HR or Org Admin, never the subject. */
    static boolean canScore(Review r, CurrentUser u) {
        return !u.isSelf(r.employeeId) && (isReviewer(r, u) || u.isHr());
    }

    static boolean isReviewer(Review r, CurrentUser u) {
        return r.reviewerId != null ? u.isSelf(r.reviewerId) : u.isHr();
    }

    /** Applies an imported row to a draft review (RV-30). Returns false when the review isn't a draft. */
    boolean applyImport(Review r, Definition def, Inputs fileInputs, Map<String, Integer> manualScores, String comments,
                        List<String> actionTexts, LocalDate followUp, boolean offlineSigned) {
        if (!"DRAFT".equals(r.status)) return false;
        if ("UPLOAD".equals(def.attendanceSource()) && fileInputs != null) {
            r.inputs = Json.write(fileInputs);
            r.attendanceProvisional = false;
        }
        Map<String, Integer> scores = scores(r);
        scores.putAll(manualScores);
        r.scores = Json.write(scores);
        if (comments != null) r.managerComments = comments;
        if (followUp != null) r.followUpDate = followUp;
        if (actionTexts != null) {
            replaceActions(r, actionTexts.stream().map(t -> new ActionInput(t, r.reviewerId, followUp)).toList());
        }
        r.source = "IMPORT";
        refreshAndRecompute(r, def);
        Result result = ReviewRules.compute(def, inputs(r), scores(r));
        if (offlineSigned && r.finalScore != null) {
            r.status = "SIGNED";
            r.offlineSigned = true; // attested by the uploader (D-21 / RV-30)
            r.contentHash = contentHash(r);
            inbox.completeTasks("review", r.getId(), TaskType.REVIEW);
        }
        runEffects(r, result); // D-07: drafts at import too, idempotent per review and action
        followUpTask(r);
        return true;
    }

    Inputs inputs(Review r) {
        return r.inputs == null ? new Inputs(null, null, null, null) : Json.read(r.inputs, Inputs.class);
    }

    Map<String, Integer> scores(Review r) {
        return new LinkedHashMap<>(Json.read(r.scores, new TypeReference<Map<String, Integer>>() {
        }));
    }

    // ---------- Internals ----------

    private enum View { FULL, SELF, STATUS, NONE }

    private View view(Review r, Employee e, CurrentUser u) {
        if (u.isHr() || isReviewer(r, u) || (e != null && EmployeeService.isDirectReport(e, u))) {
            return u.isSelf(r.employeeId) ? View.SELF : View.FULL;
        }
        if (u.isSelf(r.employeeId)) return View.SELF;
        if (u.has(Role.FINANCE)) return View.STATUS;
        return View.NONE;
    }

    private Review visible(UUID id) {
        CurrentUser u = CurrentUser.get();
        Review r = reviews.findInOrg(id).orElseThrow(() -> ApiException.notFound("Review"));
        if (view(r, employees.findInOrg(r.employeeId).orElse(null), u) == View.NONE) throw ApiException.notFound("Review");
        return r;
    }

    private Review editable(UUID id) {
        CurrentUser u = CurrentUser.get();
        Review r = visible(id);
        if (u.isSelf(r.employeeId)) throw ApiException.selfAction();
        if (!canScore(r, u)) throw ApiException.forbidden();
        if (!"DRAFT".equals(r.status)) throw ApiException.conflict("REVIEW_LOCKED", "Only a draft can be edited. HR can reopen it");
        return r;
    }

    private Review own(UUID id) {
        Review r = visible(id);
        if (!CurrentUser.get().isSelf(r.employeeId)) throw ApiException.forbidden();
        return r;
    }

    private Review hrAction(UUID id) {
        CurrentUser u = CurrentUser.get();
        if (!u.isHr()) throw ApiException.forbidden();
        Review r = visible(id);
        if (u.isSelf(r.employeeId)) throw ApiException.selfAction();
        return r;
    }

    private ReviewResponse transitioned(Review r, String action) {
        r.updatedAt = Instant.now();
        reviews.flush(); // @Version: two people acting on one review -> 409 for the second
        audit.record(action, "review", r.getId(), r.status);
        return response(r, employeeService.require(r.employeeId), CurrentUser.get(), true);
    }

    private void refreshAndRecompute(Review r, Definition def) {
        if (!"UPLOAD".equals(def.attendanceSource()) && r.attendanceOverrideReason == null && "DRAFT".equals(r.status)) {
            Cycle c = cycle(r.cycleId);
            Employee e = employeeService.require(r.employeeId);
            setSystemInputs(r, attendance.forRange(List.of(e), c.periodStart, c.periodEnd).get(e.getId()), def);
        }
        recompute(r, def);
    }

    private static void setSystemInputs(Review r, AttendanceTotals.Totals t, Definition def) {
        if ("UPLOAD".equals(def.attendanceSource()) || t == null) return;
        r.inputs = Json.write(new Inputs(t.expectedDays(), t.presentDays(), t.absentWithNotice(), t.absentNoNotice()));
        r.attendanceProvisional = !t.closed();
    }

    /** RV-01: server computes every derived value. */
    private void recompute(Review r, Definition def) {
        Result result = ReviewRules.compute(def, inputs(r), scores(r));
        r.attendanceScore = result.attendanceScore();
        r.finalScore = result.finalScore();
        r.rating = result.rating();
        r.flags = Json.write(result.flags());
        r.updatedAt = Instant.now();
    }

    private void replaceActions(Review r, List<ActionInput> list) {
        actions.deleteByReviewId(r.getId());
        actions.flush();
        for (ActionInput in : list) {
            Action a = new Action();
            a.reviewId = r.getId();
            a.text = in.text().trim();
            a.ownerId = in.ownerId();
            a.dueDate = in.dueDate();
            actions.save(a);
        }
    }

    private int voidSignatures(Review r) {
        int n = 0;
        for (Signature s : signatures.findByReviewIdOrderBySignedAt(r.getId())) {
            if (s.voidedAt == null) {
                s.voidedAt = Instant.now();
                n++;
            }
        }
        return n;
    }

    /** RV-18 / D-07: each action once per review, at import and at close. */
    private void runEffects(Review r, Result result) {
        String name = name(r);
        for (String action : result.actions()) {
            if (effects.existsByReviewIdAndAction(r.getId(), action)) continue;
            Effect e = new Effect();
            e.reviewId = r.getId();
            e.action = action;
            effects.saveAndFlush(e);
            switch (action) {
                case "WARNING" -> {
                    String why = result.flags().isEmpty() ? "Rating: " + result.rating() : "Flag: " + String.join(", ", result.flags());
                    UUID w = discipline.warningDraft(r.employeeId, r.getId(), result.flags().isEmpty() ? "PERFORMANCE" : "ATTENDANCE",
                            "Raised by the performance review (" + why + "). Review and edit before issuing.");
                    inbox.task(NewTask.forRole("HR", TaskType.FOLLOWUP, "Warning draft for " + name + " needs a decision",
                            "/warnings/" + w, "warning", w, r.employeeId));
                }
                case "PIP_30" -> {
                    UUID p = discipline.pipDraft(r.employeeId, r.getId(), r.reviewerId, "Reach Meets expectations within 30 days");
                    inbox.task(NewTask.forRole("HR", TaskType.FOLLOWUP, "Improvement plan draft for " + name,
                            "/pips/" + p, "pip", p, r.employeeId));
                }
                case "RECOGNITION" -> inbox.task(NewTask.forRole("HR", TaskType.FOLLOWUP, "Recognition letter for " + name,
                        "/reviews/" + r.getId(), "review_recognition", r.getId(), r.employeeId));
                default -> {
                }
            }
        }
    }

    private void followUpTask(Review r) {
        if (r.followUpDate == null || inbox.hasOpenTask("review_followup", r.getId())) return;
        NewTask t = r.reviewerId != null
                ? NewTask.forPerson(r.reviewerId, TaskType.FOLLOWUP, "Follow up with " + name(r), "/reviews/" + r.getId(), "review_followup", r.getId(), r.employeeId)
                : NewTask.forRole("HR", TaskType.FOLLOWUP, "Follow up with " + name(r), "/reviews/" + r.getId(), "review_followup", r.getId(), r.employeeId);
        inbox.task(t.due(r.followUpDate));
    }

    private void storePdf(Review r, Definition def) {
        documents.attachGenerated(r.employeeId, EmployeeDocument.Category.REVIEW, "Performance review - " + cycle(r.cycleId).name,
                renderPdf(r, def), false, true);
    }

    private byte[] renderPdf(Review r, Definition def) {
        Organization org = orgs.require(CurrentUser.get().orgId());
        Cycle c = cycle(r.cycleId);
        Employee e = employeeService.require(r.employeeId);
        Inputs in = inputs(r);
        Map<String, Integer> scores = ReviewRules.compute(def, in, scores(r)).scores();
        DateTimeFormatter f = DateTimeFormatter.ofPattern("d MMM yyyy");
        List<String> lines = new ArrayList<>();
        lines.add(e.fullName() + " (" + e.getEmployeeNumber() + ")");
        lines.add(c.name + ": " + c.periodStart.format(f) + " to " + c.periodEnd.format(f));
        lines.add("Attendance: " + in.presentDays() + " of " + in.expectedDays() + " expected days present; "
                + in.absentWithNotice() + " absent with notice, " + in.absentNoNotice() + " without notice"
                + (r.attendanceOverrideReason != null ? " (overridden: " + r.attendanceOverrideReason + ")" : ""));
        for (ReviewRules.Criterion cr : def.criteria()) {
            lines.add(cr.label() + " (" + cr.weight().stripTrailingZeros().toPlainString() + "%): " + (scores.get(cr.key()) == null ? "-" : scores.get(cr.key())));
        }
        lines.add("Final score: " + (r.finalScore == null ? "incomplete" : r.finalScore + " / 100") + (r.rating != null ? " - " + r.rating : ""));
        List<String> flags = Json.read(r.flags, new TypeReference<List<String>>() {
        });
        if (!flags.isEmpty()) lines.add("Flags: " + String.join(", ", flags));
        if (r.managerComments != null) lines.add("Comments: " + r.managerComments);
        actions.findByReviewIdOrderByCreatedAt(r.getId()).forEach(a -> lines.add("Agreed action: " + a.text + (a.dueDate != null ? " (by " + a.dueDate.format(f) + ")" : "")));
        if (r.followUpDate != null) lines.add("Follow-up: " + r.followUpDate.format(f));
        if (r.offlineSigned) lines.add("Signed by both parties on paper (attested on upload).");
        signatures.findByReviewIdOrderBySignedAt(r.getId()).stream().filter(s -> s.voidedAt == null).forEach(s ->
                lines.add("Signed by " + s.typedName + " (" + s.role.toLowerCase() + ") on " + s.signedAt + ", hash " + s.contentHash.substring(0, 12)));
        return Pdf.letter(org.getName(), "Performance review", lines);
    }

    /** SHA-256 over the canonical content both parties sign (RV-15). Ticking actions isn't content. */
    String contentHash(Review r) {
        Map<String, Object> canon = new LinkedHashMap<>();
        canon.put("review", r.getId().toString());
        canon.put("employee", r.employeeId.toString());
        canon.put("inputs", r.inputs);
        canon.put("scores", new java.util.TreeMap<>(scores(r)));
        canon.put("final", r.finalScore);
        canon.put("rating", r.rating);
        canon.put("flags", r.flags);
        canon.put("comments", r.managerComments);
        canon.put("followUp", r.followUpDate == null ? null : r.followUpDate.toString());
        canon.put("actions", actions.findByReviewIdOrderByCreatedAt(r.getId()).stream().map(a -> a.text).toList());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Json.write(canon).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private String name(Review r) {
        return employees.findInOrg(r.employeeId).map(Employee::displayName).orElse("an employee");
    }

    private Map<UUID, Employee> people(List<Review> list) {
        return employees.findByIdIn(list.stream().map(r -> r.employeeId).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(Employee::getId, Function.identity()));
    }

    ReviewResponse response(Review r, Employee e, CurrentUser u, boolean detail) {
        View v = view(r, e, u);
        String name = e == null ? null : e.displayName();
        if (v == View.STATUS) {
            return new ReviewResponse(r.getId(), r.cycleId, r.employeeId, name, null, r.status, null, null, null, null, null, null,
                    null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
        }
        Map<String, Object> self = r.selfAssessment == null ? null : Json.read(r.selfAssessment, new TypeReference<Map<String, Object>>() {
        });
        boolean hidden = v == View.SELF && BEFORE_SHARED.contains(r.status); // RV-13
        Permissions perms = new Permissions(
                "DRAFT".equals(r.status) && canScore(r, u),
                "DRAFT".equals(r.status) && canScore(r, u) && r.finalScore != null,
                "SUBMITTED".equals(r.status) && u.isHr() && !u.isSelf(r.employeeId),
                canScore(r, u) && ("SUBMITTED".equals(r.status) || "HR_REVIEWED".equals(r.status)),
                u.isSelf(r.employeeId) && "SHARED".equals(r.status),
                ("SHARED".equals(r.status) || "ACKNOWLEDGED".equals(r.status)) && (u.isSelf(r.employeeId) || isReviewer(r, u)),
                u.isHr() && !u.isSelf(r.employeeId) && !Set.of("DRAFT", "CLOSED").contains(r.status),
                u.isHr() && !u.isSelf(r.employeeId) && "SIGNED".equals(r.status),
                u.isSelf(r.employeeId) && "DRAFT".equals(r.status));
        if (hidden) {
            return new ReviewResponse(r.getId(), r.cycleId, r.employeeId, name, null, r.status, null, null, null, null, null, null,
                    null, null, null, null, null, null, null, null, null, null, null, self, null, null, perms);
        }
        Inputs in = inputs(r);
        Definition def = detail ? definition(template(r.templateId)) : null;
        String outcome = def == null ? null : java.util.Optional.ofNullable(ReviewRules.band(r.finalScore, def.bands())).map(ReviewRules.Band::outcome).orElse(null);
        List<ActionResponse> acts = detail ? actions.findByReviewIdOrderByCreatedAt(r.getId()).stream()
                .map(a -> new ActionResponse(a.getId(), a.text, a.ownerId, a.dueDate, a.doneAt)).toList() : null;
        List<SignatureResponse> sigs = detail ? signatures.findByReviewIdOrderBySignedAt(r.getId()).stream()
                .map(s -> new SignatureResponse(s.signerId, s.role, s.typedName, s.signedAt, s.voidedAt)).toList() : null;
        Map<String, Integer> allScores = new LinkedHashMap<>(scores(r));
        if (r.attendanceScore != null && def != null) {
            def.criteria().stream().filter(ReviewRules.Criterion::auto).findFirst().ifPresent(c -> allScores.put(c.key(), r.attendanceScore));
        }
        BigDecimal pct = in.pct() == null ? null : in.pct().multiply(BigDecimal.valueOf(100)).setScale(1, java.math.RoundingMode.HALF_UP);
        return new ReviewResponse(r.getId(), r.cycleId, r.employeeId, name, r.reviewerId, r.status, r.source, in, pct,
                r.attendanceProvisional, r.attendanceOverrideReason, allScores, r.attendanceScore, r.finalScore, r.rating,
                outcome, Json.read(r.flags, new TypeReference<List<String>>() {
        }), r.managerComments, r.employeeComments, r.disputeComment, r.followUpDate, acts, sigs, self,
                r.offlineSigned, r.attendanceChanged, perms);
    }

    private void validate(Definition d) {
        List<String> errors = ReviewRules.validate(d);
        if (!errors.isEmpty()) {
            throw ApiException.unprocessable("TEMPLATE_INVALID", errors.getFirst()).withDetails(Map.of("errors", errors));
        }
    }

    private void apply(Template t, TemplateInput in) {
        t.name = in.name().trim();
        t.departmentIds = ReviewRecords.csv(in.departmentIds());
        t.definition = Json.write(in.definition());
        if (in.active() != null) t.active = in.active();
    }

    private void applyCycle(Cycle c, CycleInput in, Template t) {
        c.name = in.name().trim();
        c.type = in.type();
        c.periodStart = in.periodStart();
        c.periodEnd = in.periodEnd();
        c.templateId = t.getId();
        c.departmentIds = ReviewRecords.csv(in.departmentIds());
        c.dueDate = in.dueDate();
        c.signoffDueDate = in.signoffDueDate();
    }

    private TemplateResponse templateResponse(Template t, List<String> warnings) {
        return new TemplateResponse(t.getId(), t.familyId, t.version, t.name, ReviewRecords.ids(t.departmentIds), definition(t),
                t.active, t.used, warnings);
    }

    private CycleResponse cycleResponse(Cycle c, boolean counts) {
        Map<String, Long> statusCounts = counts ? reviews.findByCycleId(c.getId()).stream()
                .collect(Collectors.groupingBy(r -> r.status, java.util.TreeMap::new, Collectors.counting())) : null;
        return new CycleResponse(c.getId(), c.name, c.type, c.periodStart, c.periodEnd, c.templateId, c.departments(), c.dueDate,
                c.signoffDueDate, c.status, c.calibration, statusCounts);
    }
}
