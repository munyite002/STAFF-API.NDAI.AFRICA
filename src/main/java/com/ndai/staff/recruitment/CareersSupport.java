package com.ndai.staff.recruitment;

import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.Json;
import com.ndai.staff.common.SystemContext;
import com.ndai.staff.inbox.Event;
import com.ndai.staff.inbox.InboxService;
import com.ndai.staff.org.Organization;
import com.ndai.staff.org.OrganizationRepository;
import com.ndai.staff.recruitment.RecruitmentDtos.EmailTemplate;
import com.ndai.staff.recruitment.RecruitmentDtos.StageTemplate;
import com.ndai.staff.recruitment.RecruitmentRecords.Application;
import com.ndai.staff.recruitment.RecruitmentRecords.Candidate;
import com.ndai.staff.recruitment.RecruitmentRecords.CandidateEmail;
import com.ndai.staff.recruitment.RecruitmentRecords.CandidateEmailRepo;
import com.ndai.staff.recruitment.RecruitmentRecords.Job;
import com.ndai.staff.recruitment.RecruitmentRecords.Settings;
import com.ndai.staff.recruitment.RecruitmentRecords.SettingsRepo;
import com.ndai.staff.recruitment.RecruitmentRecords.Skill;
import com.ndai.staff.recruitment.RecruitmentRecords.SkillRepo;
import com.ndai.staff.recruitment.RecruitmentRecords.StageKind;
import com.ndai.staff.recruitment.RecruitmentRecords.TeamRepo;
import com.ndai.staff.recruitment.RecruitmentRecords.TeamRole;
import com.ndai.staff.security.CurrentUser;
import org.jsoup.Jsoup;
import org.jsoup.safety.Safelist;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** Shared pieces: org settings (with defaults), the skills dictionary, tokens, URLs, candidate emails, team lookups. */
@Component
class CareersSupport {

    static final SecureRandom RANDOM = new SecureRandom();
    private static final String REF_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";

    /** Allowlist for job descriptions: headings, paragraphs, lists, links, bold, italic. */
    static final Safelist DESCRIPTION = new Safelist()
            .addTags("h2", "h3", "h4", "p", "br", "ul", "ol", "li", "strong", "b", "em", "i", "a")
            .addAttributes("a", "href")
            .addProtocols("a", "href", "http", "https", "mailto")
            .addEnforcedAttribute("a", "rel", "nofollow noopener");

    static final List<String> EMAIL_VARIABLES = List.of("firstName", "jobTitle", "orgName", "referenceNo", "statusLink",
            "interviewDetails", "calendarLink", "offerLink", "applyLink", "renewLink", "careersPageUrl");

    private final SettingsRepo settings;
    private final SkillRepo skills;
    private final TeamRepo team;
    private final CandidateEmailRepo emails;
    private final OrganizationRepository orgs;
    private final InboxService inbox;
    private final JdbcTemplate jdbc;

    CareersSupport(SettingsRepo settings, SkillRepo skills, TeamRepo team, CandidateEmailRepo emails, OrganizationRepository orgs,
                   InboxService inbox, JdbcTemplate jdbc) {
        this.settings = settings;
        this.skills = skills;
        this.team = team;
        this.emails = emails;
        this.orgs = orgs;
        this.inbox = inbox;
        this.jdbc = jdbc;
    }

    // ---------- Settings ----------

    /** The org's careers settings, created with defaults (and a seeded skills dictionary) on first use. */
    Settings settings() {
        return settings.current().orElseGet(() -> {
            Organization org = orgs.require(CurrentUser.get().orgId());
            Settings s = new Settings();
            // Public slugs are unique across orgs; this session only sees its own org, so ask the table directly.
            boolean taken = Boolean.TRUE.equals(jdbc.queryForObject(
                    "select exists (select 1 from recruitment_settings where public_slug = ?)", Boolean.class, org.getSlug()));
            s.publicSlug = taken ? org.getSlug() + "-" + suffix().toLowerCase() : org.getSlug();
            s.defaultWeights = Json.write(MatchScorer.Weights.defaults());
            s.stageTemplate = Json.write(defaultStages());
            s.emailTemplates = Json.write(defaultEmails());
            s.scorecardCriteria = Json.write(List.of("Technical skill", "Communication", "Problem solving", "Culture add"));
            s.privacyNotice = "Your application goes to " + org.getName() + "'s hiring team and is used for this vacancy only"
                    + " (and future roles, if you tick the talent pool box). Screening questions and an automated match score"
                    + " help rank applications, but people make every decision. We keep applications for 12 months after the"
                    + " job closes. You can withdraw or ask us to delete your data from your status link at any time.";
            settings.saveAndFlush(s);
            if (skills.count() == 0) {
                MatchScorer.seedDictionary().forEach((canonical, syns) -> {
                    Skill k = new Skill();
                    k.canonical = canonical;
                    k.label = syns.getFirst();
                    k.synonyms = syns.toArray(String[]::new);
                    skills.save(k);
                });
            }
            return s;
        });
    }

    static List<StageTemplate> defaultStages() {
        return List.of(
                new StageTemplate("Applied", StageKind.ACTIVE, "Received", null),
                new StageTemplate("Screening", StageKind.ACTIVE, "Under review", null),
                new StageTemplate("Shortlisted", StageKind.ACTIVE, "Under review", null),
                new StageTemplate("Interview", StageKind.ACTIVE, "Interviewing", "STAGE_INTERVIEW"),
                new StageTemplate("Assessment", StageKind.ACTIVE, "Interviewing", null),
                new StageTemplate("Offer", StageKind.ACTIVE, "Offer", null),
                new StageTemplate("Hired", StageKind.HIRED, "Offer", null),
                new StageTemplate("Rejected", StageKind.REJECTED, "Closed", "REGRET"),
                new StageTemplate("Withdrawn", StageKind.WITHDRAWN, "Closed", null),
                new StageTemplate("On hold", StageKind.ON_HOLD, "Under review", null));
    }

    static Map<String, EmailTemplate> defaultEmails() {
        Map<String, EmailTemplate> m = new LinkedHashMap<>();
        m.put("ACKNOWLEDGEMENT", new EmailTemplate("We received your application for {{jobTitle}}",
                "Hello {{firstName}},\n\nThank you for applying for {{jobTitle}} at {{orgName}}. Your reference number is"
                        + " {{referenceNo}}.\n\nWe review every application and will be in touch. You can check your status,"
                        + " withdraw, or ask us to delete your data here:\n{{statusLink}}\n\n{{orgName}} hiring team\n"));
        m.put("REGRET", new EmailTemplate("Your application for {{jobTitle}}",
                "Hello {{firstName}},\n\nThank you for your interest in {{jobTitle}} at {{orgName}} and for the time you put"
                        + " into your application. After careful review, we won't be moving forward with it this time.\n\n"
                        + "We wish you well in your search.\n\n{{orgName}} hiring team\n"));
        m.put("STAGE_INTERVIEW", new EmailTemplate("Next step for {{jobTitle}}",
                "Hello {{firstName}},\n\nGood news: we'd like to invite you to interview for {{jobTitle}}. We'll send the"
                        + " date and time shortly.\n\nYour status: {{statusLink}}\n\n{{orgName}} hiring team\n"));
        m.put("INTERVIEW_INVITE", new EmailTemplate("Interview for {{jobTitle}} at {{orgName}}",
                "Hello {{firstName}},\n\nYour interview for {{jobTitle}}:\n\n{{interviewDetails}}\n\nAdd it to your calendar:"
                        + " {{calendarLink}}\n\n{{orgName}} hiring team\n"));
        m.put("INTERVIEW_REMINDER", new EmailTemplate("Reminder: interview for {{jobTitle}}",
                "Hello {{firstName}},\n\nA reminder of your interview for {{jobTitle}}:\n\n{{interviewDetails}}\n\n{{orgName}} hiring team\n"));
        m.put("INTERVIEW_CANCELLED", new EmailTemplate("Interview for {{jobTitle}} cancelled",
                "Hello {{firstName}},\n\nYour interview for {{jobTitle}} has been cancelled. We'll be in touch about next"
                        + " steps.\n\n{{orgName}} hiring team\n"));
        m.put("OFFER", new EmailTemplate("Your offer from {{orgName}}",
                "Hello {{firstName}},\n\nWe're delighted to offer you the role of {{jobTitle}} at {{orgName}}. Read your offer"
                        + " letter and accept or decline here:\n{{offerLink}}\n\n{{orgName}} hiring team\n"));
        m.put("TALENT_POOL_INVITE", new EmailTemplate("A new role at {{orgName}}: {{jobTitle}}",
                "Hello {{firstName}},\n\nYou asked us to keep your details for future roles. We think {{jobTitle}} could suit"
                        + " you. Read more and apply here:\n{{applyLink}}\n\n{{orgName}} hiring team\n"));
        m.put("TALENT_POOL_RENEWAL", new EmailTemplate("Keep your details with {{orgName}}?",
                "Hello {{firstName}},\n\nWe've kept your details for future roles at {{orgName}}. If you'd like us to keep them"
                        + " longer, confirm here:\n{{renewLink}}\n\nIf not, do nothing and we'll delete them when the period"
                        + " ends.\n\n{{orgName}} hiring team\n"));
        return m;
    }

    Map<String, EmailTemplate> emailTemplates(Settings s) {
        Map<String, EmailTemplate> merged = new LinkedHashMap<>(defaultEmails());
        merged.putAll(Json.read(s.emailTemplates, new TypeReference<Map<String, EmailTemplate>>() {
        }));
        return merged;
    }

    List<StageTemplate> stageTemplate(Settings s) {
        return Json.read(s.stageTemplate, new TypeReference<List<StageTemplate>>() {
        });
    }

    List<String> scorecardCriteria(Settings s) {
        return Json.read(s.scorecardCriteria, new TypeReference<List<String>>() {
        });
    }

    /** Canonical skill key to its search terms (label and synonyms). */
    Map<String, List<String>> dictionary() {
        Map<String, List<String>> d = new LinkedHashMap<>();
        for (Skill s : skills.findAllByOrderByLabel()) {
            Set<String> terms = new LinkedHashSet<>();
            terms.add(s.label);
            terms.addAll(List.of(s.synonyms));
            terms.add(s.canonical.replace('_', ' '));
            d.put(s.canonical, new ArrayList<>(terms));
        }
        return d;
    }

    Map<String, String> skillLabels() {
        Map<String, String> m = new LinkedHashMap<>();
        for (Skill s : skills.findAllByOrderByLabel()) m.put(s.canonical, s.label);
        return m;
    }

    // ---------- URLs ----------

    /** Always built by the API: the custom apply domain if set, else the staff portal. */
    String applyUrl(Settings s, Job j, String src) {
        String base = s.customApplyDomain != null && !s.customApplyDomain.isBlank()
                ? "https://" + s.customApplyDomain + "/jobs/" + j.slug + "/apply"
                : inbox.frontendUrl() + "/careers/" + s.publicSlug + "/jobs/" + j.slug + "/apply";
        return src == null ? base : base + "?src=" + src;
    }

    /** From the website's own URL pattern, else the staff portal's fallback job page. */
    String detailUrl(Settings s, Job j) {
        return s.jobDetailUrlPattern != null && !s.jobDetailUrlPattern.isBlank()
                ? s.jobDetailUrlPattern.replace("{slug}", j.slug)
                : inbox.frontendUrl() + "/careers/" + s.publicSlug + "/jobs/" + j.slug;
    }

    String careersPageUrl(Settings s) {
        return s.careersPageUrl != null && !s.careersPageUrl.isBlank() ? s.careersPageUrl : inbox.frontendUrl() + "/careers/" + s.publicSlug;
    }

    String statusLink(String token) {
        return inbox.frontendUrl() + "/careers/status/" + token;
    }

    String offerLink(String token) {
        return inbox.frontendUrl() + "/offer/" + token;
    }

    String portal(String path) {
        return inbox.frontendUrl() + path;
    }

    // ---------- Candidate emails ----------

    /**
     * Renders a template and queues it: now through the outbox, or later (status SCHEDULED, sent by a job). Logged per
     * application either way. Plain text, so values aren't escaped.
     */
    CandidateEmail email(Settings s, String key, Application a, Candidate c, String jobTitle, Map<String, String> vars, Instant sendAfter) {
        EmailTemplate t = emailTemplates(s).get(key);
        if (t == null) throw ApiException.badRequest("Unknown email template " + key);
        Map<String, String> all = new LinkedHashMap<>();
        all.put("firstName", c.firstName);
        all.put("jobTitle", jobTitle);
        all.put("orgName", orgs.require(s.getOrgId()).getName());
        all.put("referenceNo", a == null ? "" : a.referenceNo);
        all.put("careersPageUrl", careersPageUrl(s));
        all.putAll(vars);
        CandidateEmail e = new CandidateEmail();
        e.applicationId = a == null ? null : a.getId();
        e.templateKey = key;
        e.recipient = c.email;
        e.subject = render(t.subject(), all);
        e.body = render(t.body(), all);
        e.sendAfter = sendAfter == null ? Instant.now() : sendAfter;
        e.status = sendAfter == null ? "SENT" : "SCHEDULED";
        if (sendAfter == null) {
            e.sentAt = Instant.now();
            inbox.emailTo(s.getOrgId(), c.email, e.subject, e.body);
        }
        return emails.save(e);
    }

    /** Hands a scheduled email to the outbox. */
    void release(CandidateEmail e) {
        inbox.emailTo(e.getOrgId(), e.recipient, e.subject, e.body);
        e.status = "SENT";
        e.sentAt = Instant.now();
    }

    static String render(String template, Map<String, String> vars) {
        String out = template;
        for (var e : vars.entrySet()) out = out.replace("{{" + e.getKey() + "}}", e.getValue() == null ? "" : e.getValue());
        return out;
    }

    // ---------- People to tell ----------

    /** Hiring manager and recruiters on the job; HR and Org Admins when the job has no team. */
    List<UUID> hiringTeam(Job j) {
        Set<UUID> ids = new LinkedHashSet<>();
        if (j.hiringManagerId != null) ids.add(j.hiringManagerId);
        team.findByJobId(j.getId()).stream().filter(m -> m.role != TeamRole.INTERVIEWER).forEach(m -> ids.add(m.employeeId));
        if (ids.isEmpty()) ids.addAll(hrPeople(j.getOrgId()));
        return new ArrayList<>(ids);
    }

    List<UUID> hrPeople(UUID orgId) {
        return jdbc.queryForList("""
                select employee_id from memberships where organization_id = ? and active and employee_id is not null
                  and (roles @> array['HR']::text[] or roles @> array['ORG_ADMIN']::text[] or roles @> array['RECRUITER']::text[])""",
                UUID.class, orgId);
    }

    void tellTeam(Job j, String title, String link) {
        inbox.notify(hiringTeam(j), Event.RECRUITMENT, title, null, link);
    }

    // ---------- Calendar files ----------

    private static final java.time.format.DateTimeFormatter ICS_TIME =
            java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(java.time.ZoneOffset.UTC);

    /** An .ics event for an interview; a cancelled interview gives a CANCELLED event so calendars remove it. */
    static String ics(RecruitmentRecords.Interview i, String summary, String orgName) {
        String where = i.venue != null && !i.venue.isBlank() ? i.venue : i.meetingUrl;
        String about = i.mode + (i.meetingUrl != null ? " - " + i.meetingUrl : "") + (orgName == null ? "" : "\n" + orgName);
        return String.join("\r\n",
                "BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//NDAI Staff//Careers//EN", "METHOD:PUBLISH",
                "BEGIN:VEVENT",
                "UID:" + i.getId() + "@careers",
                "DTSTAMP:" + ICS_TIME.format(Instant.now()),
                "DTSTART:" + ICS_TIME.format(i.startsAt),
                "DTEND:" + ICS_TIME.format(i.endsAt()),
                "SEQUENCE:" + i.updatedAt.getEpochSecond() / 60 % 100000,
                "SUMMARY:" + icsText(summary),
                where == null ? "LOCATION:" : "LOCATION:" + icsText(where),
                "DESCRIPTION:" + icsText(about),
                "STATUS:" + ("CANCELLED".equals(i.status) ? "CANCELLED" : "CONFIRMED"),
                "END:VEVENT", "END:VCALENDAR", "");
    }

    static org.springframework.http.ResponseEntity<byte[]> icsResponse(String ics) {
        return org.springframework.http.ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename=\"interview.ics\"")
                .contentType(org.springframework.http.MediaType.parseMediaType("text/calendar; charset=utf-8"))
                .body(ics.getBytes(StandardCharsets.UTF_8));
    }

    private static String icsText(String s) {
        return s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\n", "\\n");
    }

    // ---------- Tokens and ids ----------

    static String newToken() {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                    (token == null ? "" : token).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String suffix() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 5; i++) sb.append(REF_ALPHABET.charAt(RANDOM.nextInt(REF_ALPHABET.length())));
        return sb.toString();
    }

    static String sanitize(String html) {
        return html == null ? null : Jsoup.clean(html, DESCRIPTION);
    }

    static String slugify(String text) {
        String s = text.toLowerCase().replaceAll("[^a-z0-9]+", "-").replaceAll("(^-+|-+$)", "");
        if (s.length() > 150) s = s.substring(0, 150);
        return s.isEmpty() ? "job" : s;
    }

    /** Runs {@code work} inside one org (public routes and jobs have no signed-in user). */
    static <T> T inOrg(UUID orgId, Supplier<T> work) {
        AtomicReference<T> out = new AtomicReference<>();
        SystemContext.runAs(orgId, () -> out.set(work.get()));
        return out.get();
    }
}
