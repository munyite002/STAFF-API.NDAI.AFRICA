package com.ndai.staff.inbox;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ndai.staff.audit.AuditService;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.inbox.InboxRecords.Channel;
import com.ndai.staff.inbox.InboxRecords.ChannelRepository;
import com.ndai.staff.inbox.InboxRecords.EmailTemplate;
import com.ndai.staff.inbox.InboxRecords.EmailTemplateRepository;
import com.ndai.staff.inbox.InboxRecords.Notification;
import com.ndai.staff.inbox.InboxRecords.NotificationRepository;
import com.ndai.staff.inbox.InboxRecords.Preference;
import com.ndai.staff.inbox.InboxRecords.PreferenceRepository;
import com.ndai.staff.inbox.InboxRecords.Task;
import com.ndai.staff.inbox.InboxRecords.TaskRepository;
import com.ndai.staff.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Tag(name = "inbox")
@RestController
@RequestMapping("/api/v1")
class InboxController {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record TaskResponse(UUID id, TaskType type, String title, String detail, String link, String resourceType,
                        UUID resourceId, UUID subjectId, String assigneeRole, LocalDate dueDate, Instant doneAt,
                        Instant createdAt, boolean canTick) {
        static TaskResponse of(Task t) {
            return new TaskResponse(t.getId(), t.type, t.title, t.detail, t.link, t.resourceType, t.resourceId, t.subjectId,
                    t.assigneeRole, t.dueDate, t.doneAt, t.createdAt, t.type.manual());
        }
    }

    record TaskPatch(@NotNull Boolean done) {
    }

    record NotificationResponse(UUID id, String type, String title, String body, String link, Instant readAt, Instant createdAt) {
        static NotificationResponse of(Notification n) {
            return new NotificationResponse(n.getId(), n.type, n.title, n.body, n.link, n.readAt, n.createdAt);
        }
    }

    record NotificationPage(List<NotificationResponse> data, Instant nextCursor, long unread) {
    }

    record ReadRequest(List<UUID> ids, boolean all) {
    }

    record Preferences(Set<Event> emailOff, Set<Event> locked) {
    }

    record PreferencesPatch(@NotNull Set<Event> emailOff) {
    }

    record ChannelSetting(@NotNull Event event, boolean email, boolean sms, boolean locked) {
    }

    record TemplateResponse(String key, String subject, String body, boolean custom, List<String> variables) {
    }

    record TemplateRequest(@NotBlank @Size(max = 255) String subject, @NotBlank @Size(max = 20000) String body) {
    }

    private final TaskRepository tasks;
    private final NotificationRepository notifications;
    private final PreferenceRepository preferences;
    private final ChannelRepository channels;
    private final EmailTemplateRepository templates;
    private final AuditService audit;

    InboxController(TaskRepository tasks, NotificationRepository notifications, PreferenceRepository preferences,
                    ChannelRepository channels, EmailTemplateRepository templates, AuditService audit) {
        this.tasks = tasks;
        this.notifications = notifications;
        this.preferences = preferences;
        this.channels = channels;
        this.templates = templates;
        this.audit = audit;
    }

    // ---------- Tasks ----------
    @Operation(summary = "My to-do list: tasks assigned to me or to a role I hold. status=open (default) or done")
    @GetMapping("/me/tasks")
    @Transactional(readOnly = true)
    List<TaskResponse> myTasks(@RequestParam(defaultValue = "open") String status) {
        CurrentUser u = CurrentUser.get();
        return tasks.findMine(u.requireEmployeeId(), roles(u), !"done".equals(status), PageRequest.of(0, 200))
                .stream().map(TaskResponse::of).toList();
    }

    @GetMapping("/me/tasks/count")
    @Transactional(readOnly = true)
    Map<String, Long> countTasks() {
        CurrentUser u = CurrentUser.get();
        return Map.of("open", tasks.countOpen(u.requireEmployeeId(), roles(u)));
    }

    @Operation(summary = "Tick or untick a task. Only PROFILE and FOLLOWUP tasks; the rest complete when their action happens")
    @PatchMapping("/tasks/{id}")
    @Transactional
    TaskResponse patchTask(@PathVariable UUID id, @Valid @RequestBody TaskPatch body) {
        CurrentUser u = CurrentUser.get();
        Task t = tasks.findInOrg(id).orElseThrow(() -> ApiException.notFound("Task"));
        boolean mine = u.isSelf(t.assigneeId) || (t.assigneeRole != null && roles(u).contains(t.assigneeRole));
        if (!mine) throw ApiException.notFound("Task");
        if (!t.type.manual()) throw ApiException.conflict("INVALID_TRANSITION", "This task completes by itself when its action is done");
        t.doneAt = body.done() ? Instant.now() : null;
        t.doneBy = body.done() ? u.userId() : null;
        return TaskResponse.of(t);
    }

    // ---------- Notifications ----------
    @Operation(summary = "My notifications, newest first. Pass nextCursor as before= for the next page")
    @GetMapping("/me/notifications")
    @Transactional(readOnly = true)
    NotificationPage myNotifications(@RequestParam(required = false) Instant before,
                                     @RequestParam(defaultValue = "30") int limit) {
        UUID me = CurrentUser.get().requireEmployeeId();
        Instant cursor = before != null ? before : Instant.now().plusSeconds(86_400);
        List<Notification> page = notifications.page(me, cursor, PageRequest.of(0, Math.min(Math.max(limit, 1), 100)));
        Instant next = page.size() < Math.min(Math.max(limit, 1), 100) ? null : page.getLast().createdAt;
        return new NotificationPage(page.stream().map(NotificationResponse::of).toList(), next,
                notifications.countByEmployeeIdAndReadAtIsNull(me));
    }

    @Operation(summary = "Mark notifications read: { ids: [...] } or { all: true }")
    @PostMapping("/me/notifications/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void markRead(@RequestBody ReadRequest body) {
        UUID me = CurrentUser.get().requireEmployeeId();
        List<Notification> list = body.all() ? notifications.findByEmployeeIdAndReadAtIsNull(me)
                : body.ids() == null || body.ids().isEmpty() ? List.of() : notifications.findByEmployeeIdAndIdIn(me, body.ids());
        Instant now = Instant.now();
        list.forEach(n -> {
            if (n.readAt == null) n.readAt = now;
        });
    }

    @GetMapping("/me/notification-preferences")
    @Transactional(readOnly = true)
    Preferences myPreferences() {
        UUID me = CurrentUser.get().requireEmployeeId();
        Set<Event> off = preferences.findByEmployeeId(me).map(p -> Arrays.stream(p.emailOff).map(Event::valueOf)
                .collect(Collectors.toSet())).orElse(Set.of());
        return new Preferences(off, lockedEvents());
    }

    @Operation(summary = "Choose which events don't email me. Locked events always email")
    @PatchMapping("/me/notification-preferences")
    @Transactional
    Preferences setPreferences(@Valid @RequestBody PreferencesPatch body) {
        UUID me = CurrentUser.get().requireEmployeeId();
        Preference p = preferences.findByEmployeeId(me).orElseGet(() -> {
            Preference n = new Preference();
            n.employeeId = me;
            return n;
        });
        p.emailOff = body.emailOff().stream().filter(e -> !e.locked).map(Event::name).toArray(String[]::new);
        preferences.save(p);
        return myPreferences();
    }

    // ---------- Org channels and email templates ----------
    @Operation(summary = "Which events send email or SMS for the whole org (Admin, HR)")
    @GetMapping("/org/notification-channels")
    @PreAuthorize("hasAnyRole('ORG_ADMIN','HR')")
    @Transactional(readOnly = true)
    List<ChannelSetting> channels() {
        Map<String, Channel> saved = channels.findAllByOrderByEvent().stream().collect(Collectors.toMap(c -> c.event, Function.identity()));
        return Arrays.stream(Event.values()).map(e -> {
            Channel c = saved.get(e.name());
            return new ChannelSetting(e, e.locked || (c != null ? c.email : e.emailByDefault), c != null ? c.sms : e.smsByDefault, e.locked);
        }).toList();
    }

    @PutMapping("/org/notification-channels")
    @PreAuthorize("hasAnyRole('ORG_ADMIN','HR')")
    @Transactional
    List<ChannelSetting> setChannels(@Valid @RequestBody List<@Valid ChannelSetting> body) {
        for (ChannelSetting s : body) {
            Channel c = channels.findByEvent(s.event().name()).orElseGet(() -> {
                Channel n = new Channel();
                n.event = s.event().name();
                return n;
            });
            c.email = s.event().locked || s.email(); // OR-10
            c.sms = s.sms();
            channels.save(c);
        }
        audit.record("org.notification_channels", "organization", CurrentUser.get().orgId(), body.size() + " events");
        return channels();
    }

    @Operation(summary = "Email templates per event. Variables: {{firstName}}, {{title}}, {{link}}")
    @GetMapping("/email-templates")
    @PreAuthorize("hasAnyRole('ORG_ADMIN','HR')")
    @Transactional(readOnly = true)
    List<TemplateResponse> emailTemplates() {
        return Arrays.stream(Event.values()).map(e -> templates.findByKey(e.name())
                .map(t -> new TemplateResponse(e.name(), t.subject, t.body, true, InboxService.VARIABLES))
                .orElse(new TemplateResponse(e.name(), InboxService.DEFAULT_SUBJECT, InboxService.DEFAULT_BODY, false,
                        InboxService.VARIABLES))).toList();
    }

    @PutMapping("/email-templates/{key}")
    @PreAuthorize("hasAnyRole('ORG_ADMIN','HR')")
    @Transactional
    TemplateResponse putTemplate(@PathVariable Event key, @Valid @RequestBody TemplateRequest body) {
        Set<String> used = new HashSet<>();
        var m = java.util.regex.Pattern.compile("\\{\\{\\s*([^}]+?)\\s*}}").matcher(body.subject() + body.body());
        while (m.find()) used.add(m.group(1));
        used.removeAll(InboxService.VARIABLES);
        if (!used.isEmpty()) throw ApiException.badRequest("Unknown variables: " + used);
        EmailTemplate t = templates.findByKey(key.name()).orElseGet(() -> {
            EmailTemplate n = new EmailTemplate();
            n.key = key.name();
            return n;
        });
        t.subject = body.subject();
        t.body = body.body();
        templates.save(t);
        audit.record("email_template.update", "email_template", t.getId(), key.name());
        return new TemplateResponse(key.name(), t.subject, t.body, true, InboxService.VARIABLES);
    }

    @Operation(summary = "Restore the default template")
    @DeleteMapping("/email-templates/{key}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAnyRole('ORG_ADMIN','HR')")
    @Transactional
    void resetTemplate(@PathVariable Event key) {
        templates.findByKey(key.name()).ifPresent(templates::delete);
    }

    /** Role names the caller can act for. Org Admins also see HR's shared tasks. */
    private static Set<String> roles(CurrentUser u) {
        Set<String> r = new HashSet<>(InboxService.roleNames(u));
        if (u.isAdmin()) r.add("HR");
        r.add("__none__"); // JPQL "in ()" needs at least one value
        return r;
    }

    private static Set<Event> lockedEvents() {
        return Arrays.stream(Event.values()).filter(e -> e.locked).collect(Collectors.toSet());
    }
}
