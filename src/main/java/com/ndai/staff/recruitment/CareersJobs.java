package com.ndai.staff.recruitment;

import com.ndai.staff.auth.Invites;
import com.ndai.staff.common.SystemContext;
import com.ndai.staff.files.FileService;
import com.ndai.staff.inbox.Event;
import com.ndai.staff.inbox.InboxService;
import com.ndai.staff.recruitment.RecruitmentRecords.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** Careers timers (spec 9.3). Each runs per org that uses careers, inside that org, one transaction per org. */
@Component
class CareersJobs {

    private static final Logger log = LoggerFactory.getLogger(CareersJobs.class);
    private static final String ZONE = "Africa/Nairobi";

    private final SettingsRepo settingsRepo;
    private final JobRepo jobs;
    private final ApplicationRepo applications;
    private final CandidateRepo candidates;
    private final StageRepo stages;
    private final CandidateEmailRepo emails;
    private final InterviewRepo interviews;
    private final PanelistRepo panelists;
    private final ScorecardRepo scorecards;
    private final OfferRepo offers;
    private final WebhookRepo deliveries;
    private final UploadRepo uploads;
    private final JobService jobService;
    private final ApplicationService applicationService;
    private final CareersSupport support;
    private final Webhooks webhooks;
    private final InboxService inbox;
    private final Invites invites;
    private final FileService files;
    private final TransactionTemplate tx;

    CareersJobs(SettingsRepo settingsRepo, JobRepo jobs, ApplicationRepo applications, CandidateRepo candidates, StageRepo stages,
                CandidateEmailRepo emails, InterviewRepo interviews, PanelistRepo panelists, ScorecardRepo scorecards, OfferRepo offers,
                WebhookRepo deliveries, UploadRepo uploads, JobService jobService, ApplicationService applicationService,
                CareersSupport support, Webhooks webhooks, InboxService inbox, Invites invites, FileService files,
                TransactionTemplate tx) {
        this.settingsRepo = settingsRepo;
        this.jobs = jobs;
        this.applications = applications;
        this.candidates = candidates;
        this.stages = stages;
        this.emails = emails;
        this.interviews = interviews;
        this.panelists = panelists;
        this.scorecards = scorecards;
        this.offers = offers;
        this.deliveries = deliveries;
        this.uploads = uploads;
        this.jobService = jobService;
        this.applicationService = applicationService;
        this.support = support;
        this.webhooks = webhooks;
        this.inbox = inbox;
        this.invites = invites;
        this.files = files;
        this.tx = tx;
    }

    /** Every 5 minutes: close published jobs whose deadline passed (when auto-close is on). */
    @Scheduled(fixedDelay = 5, timeUnit = java.util.concurrent.TimeUnit.MINUTES, initialDelay = 1)
    void autoClose() {
        forEachOrg("careers-auto-close", s -> {
            Instant now = Instant.now();
            for (Job j : jobs.findByStatusOrderByPublishedAtDesc(JobStatus.PUBLISHED)) {
                if (j.autoClose && j.deadlineAt != null && !j.deadlineAt.isAfter(now)) {
                    jobService.closeJob(j);
                    support.tellTeam(j, j.title + " closed automatically at its deadline", "/recruitment/jobs/" + j.getId());
                }
            }
        });
    }

    /** Every 15 minutes: hand delayed emails (regrets sent "later") to the outbox. */
    @Scheduled(fixedDelay = 15, timeUnit = java.util.concurrent.TimeUnit.MINUTES, initialDelay = 2)
    void releaseEmails() {
        forEachOrg("careers-emails", s -> emails.findTop100ByStatusAndSendAfterBefore("SCHEDULED", Instant.now()).forEach(support::release));
    }

    /** Hourly: reject not-eligible applications once the 48-hour hold passes (jobs with auto-reject on). */
    @Scheduled(cron = "0 7 * * * *", zone = ZONE)
    void autoReject() {
        forEachOrg("careers-auto-reject", s -> {
            for (Application a : applications.findByAutoRejectAtBefore(Instant.now())) {
                a.autoRejectAt = null;
                if (!"NOT_ELIGIBLE".equals(a.eligibility) || a.anonymizedAt != null) continue;
                Stage current = stages.findById(a.stageId).orElseThrow();
                if (current.kind != StageKind.ACTIVE && current.kind != StageKind.ON_HOLD) continue;
                Job j = jobs.findInOrg(a.jobId).orElseThrow();
                applicationService.moveTo(a, j, applicationService.stageOfKind(j, StageKind.REJECTED), "Automatic: failed a must-have question",
                        RecruitmentDtos.RejectReason.FAILED_KNOCKOUT, RecruitmentDtos.SendEmail.LATER);
            }
        });
    }

    /** Every 10 minutes: interview reminders 24 h and 1 h before; scorecard nudges 2 h after the end. */
    @Scheduled(fixedDelay = 10, timeUnit = java.util.concurrent.TimeUnit.MINUTES, initialDelay = 3)
    void interviewReminders() {
        forEachOrg("careers-interviews", s -> {
            Instant now = Instant.now();
            for (Interview i : interviews.findByStatusAndStartsAtBetween("SCHEDULED", now, now.plus(Duration.ofHours(24)))) {
                boolean within1h = !i.startsAt.isAfter(now.plus(Duration.ofHours(1)));
                if (within1h ? i.reminded1hAt != null : i.reminded24hAt != null) continue;
                Application a = applications.findInOrg(i.applicationId).orElseThrow();
                Job j = jobs.findInOrg(a.jobId).orElseThrow();
                Candidate c = candidates.findById(a.candidateId).orElseThrow();
                if (a.anonymizedAt == null) {
                    support.email(support.settings(), "INTERVIEW_REMINDER", a, c, j.title, Map.of("interviewDetails", HiringService.details(i)), null);
                }
                inbox.notify(panelists.findByInterviewId(i.getId()).stream().map(p -> p.employeeId).toList(), Event.INTERVIEW,
                        "Interview " + (within1h ? "within the hour" : "tomorrow") + ": " + c.name() + " for " + j.title, null,
                        "/recruitment/interviews/" + i.getId());
                if (within1h) i.reminded1hAt = now;
                i.reminded24hAt = i.reminded24hAt == null ? now : i.reminded24hAt;
            }
            for (Interview i : interviews.findByStartsAtBetweenOrderByStartsAt(now.minus(Duration.ofDays(7)), now)) {
                if ("CANCELLED".equals(i.status) || i.scorecardNudgedAt != null || i.endsAt().plus(Duration.ofHours(2)).isAfter(now)) continue;
                Set<UUID> done = scorecards.findByInterviewId(i.getId()).stream().filter(x -> x.submittedAt != null)
                        .map(x -> x.employeeId).collect(Collectors.toSet());
                List<UUID> due = panelists.findByInterviewId(i.getId()).stream().map(p -> p.employeeId).filter(e -> !done.contains(e)).toList();
                inbox.notify(due, Event.INTERVIEW, "Scorecard due: " + i.round, null, "/recruitment/interviews/" + i.getId());
                i.scorecardNudgedAt = now;
            }
        });
    }

    /** Hourly: sent offers past their expiry become EXPIRED. */
    @Scheduled(cron = "0 12 * * * *", zone = ZONE)
    void expireOffers() {
        forEachOrg("careers-offers", s -> {
            for (Offer o : offers.findByStatusAndExpiresAtBefore(OfferStatus.SENT, Instant.now())) {
                o.status = OfferStatus.EXPIRED;
                Application a = applications.findInOrg(o.applicationId).orElseThrow();
                Job j = jobs.findInOrg(a.jobId).orElseThrow();
                support.tellTeam(j, "Offer for " + j.title + " (" + a.referenceNo + ") expired unanswered", "/recruitment/applications/" + a.getId());
            }
        });
    }

    /** Every 30 seconds: deliver website webhooks (retries at 1, 5, 30, 120 minutes). */
    @Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
    void sendWebhooks() {
        forEachOrg("careers-webhooks", s -> {
            for (WebhookDelivery d : deliveries.findTop50ByStatusAndNextRetryAtBeforeOrderByCreatedAt("PENDING", Instant.now())) {
                if (s.webhookUrl == null || s.webhookUrl.isBlank()) {
                    d.status = "FAILED";
                    d.lastError = "No webhook URL";
                } else {
                    webhooks.attempt(d, s);
                }
            }
        });
    }

    /** Daily 07:00: staff-portal invites for new hires whose start date has come. */
    @Scheduled(cron = "0 0 7 * * *", zone = ZONE)
    void startDateInvites() {
        forEachOrg("careers-start-invites", s -> {
            for (Application a : applications.findByInviteOnLessThanEqualAndInvitedAtIsNull(LocalDate.now(ApplicationService.NAIROBI))) {
                if (a.employeeId != null) invites.sendIfNoLogin(s.getOrgId(), a.employeeId);
                a.invitedAt = Instant.now();
            }
        });
    }

    /** Daily 09:00: tell the recruiters when a deadline is 3 days away and fewer than 5 people applied (once per job). */
    @Scheduled(cron = "0 0 9 * * *", zone = ZONE)
    void lowApplications() {
        forEachOrg("careers-low-applications", s -> {
            Instant now = Instant.now();
            for (Job j : jobs.findByStatusOrderByPublishedAtDesc(JobStatus.PUBLISHED)) {
                if (j.deadlineAt == null || j.deadlineAt.isBefore(now) || j.deadlineAt.isAfter(now.plus(Duration.ofDays(3)))) continue;
                if (applications.countByJobId(j.getId()) >= 5) continue;
                String link = "/recruitment/jobs/" + j.getId();
                List<UUID> team = support.hiringTeam(j).stream()
                        .filter(id -> !inbox.notifiedSince(id, Event.RECRUITMENT, link + "?low", now.minus(Duration.ofDays(4)))).toList();
                inbox.notify(team, Event.RECRUITMENT, j.title + " closes in 3 days with fewer than 5 applications", null, link + "?low");
            }
        });
    }

    /** Daily 02:00: anonymize applicants once their retention ends; drop uploads never attached. */
    @Scheduled(cron = "0 0 2 * * *", zone = ZONE)
    void retention() {
        forEachOrg("careers-retention", s -> {
            Instant now = Instant.now();
            Instant cutoff = now.minus(Duration.ofDays(30L * s.applicationRetentionMonths));
            for (Candidate c : candidates.findByAnonymizedAtIsNull()) {
                if (c.employeeId != null) continue; // hired: their data lives on the employee record
                if (c.talentPoolConsent && c.retentionUntil != null && c.retentionUntil.isAfter(now)) continue;
                List<Application> apps = applications.findByCandidateIdOrderBySubmittedAtDesc(c.getId());
                if (apps.isEmpty() || apps.stream().anyMatch(a -> a.employeeId != null)) continue;
                boolean allExpired = apps.stream().allMatch(a -> jobs.findInOrg(a.jobId)
                        .map(j -> j.closedAt != null && j.closedAt.isBefore(cutoff)).orElse(true));
                if (allExpired) applicationService.anonymizeCandidate(c);
            }
            for (Upload u : uploads.findByUsedAtIsNullAndExpiresAtBefore(now.minus(Duration.ofHours(1)))) {
                UUID fileId = u.fileId;
                uploads.delete(u);
                uploads.flush();
                try {
                    files.delete(files.require(fileId));
                } catch (RuntimeException ignored) {
                    // already gone
                }
            }
        });
    }

    /** Monthly (1st, 03:00): ask talent-pool members whose time ends within 60 days whether to keep their details. */
    @Scheduled(cron = "0 0 3 1 * *", zone = ZONE)
    void talentPoolRenewals() {
        forEachOrg("careers-pool-renewal", s -> {
            Instant now = Instant.now();
            for (Candidate c : candidates.pool(now)) {
                if (c.retentionUntil.isAfter(now.plus(Duration.ofDays(60)))) continue;
                if (c.renewalSentAt != null && c.renewalSentAt.isAfter(now.minus(Duration.ofDays(25)))) continue;
                String token = CareersSupport.newToken();
                c.renewTokenHash = CareersSupport.hash(token);
                c.renewalSentAt = now;
                support.email(s, "TALENT_POOL_RENEWAL", null, c, "", Map.of("renewLink", support.portal("/careers/renew/" + token)), null);
            }
        });
    }

    /** Only orgs that turned careers on (have settings); runs as that org. */
    private void forEachOrg(String job, Consumer<Settings> work) {
        for (Settings root : settingsRepo.findAll()) {
            try {
                SystemContext.runAs(root.getOrgId(), () -> tx.executeWithoutResult(st ->
                        work.accept(settingsRepo.current().orElseThrow())));
            } catch (RuntimeException e) {
                log.error("Job {} failed for org={}", job, root.getOrgId(), e);
            }
        }
    }
}
