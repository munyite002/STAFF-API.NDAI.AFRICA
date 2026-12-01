package com.ndai.staff.inbox;

import com.ndai.staff.employee.Employee;
import com.ndai.staff.employee.EmployeeRepository;
import com.ndai.staff.inbox.InboxRecords.Channel;
import com.ndai.staff.inbox.InboxRecords.ChannelRepository;
import com.ndai.staff.inbox.InboxRecords.EmailTemplateRepository;
import com.ndai.staff.inbox.InboxRecords.Notification;
import com.ndai.staff.inbox.InboxRecords.NotificationRepository;
import com.ndai.staff.inbox.InboxRecords.OutboxMessage;
import com.ndai.staff.inbox.InboxRecords.OutboxRepository;
import com.ndai.staff.inbox.InboxRecords.Preference;
import com.ndai.staff.inbox.InboxRecords.PreferenceRepository;
import com.ndai.staff.inbox.InboxRecords.Task;
import com.ndai.staff.inbox.InboxRecords.TaskRepository;
import com.ndai.staff.security.CurrentUser;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The one place other modules create tasks, notifications and outgoing email/SMS.
 * Call it inside the transaction that causes the event (CO-01); delivery happens after commit from the outbox.
 */
@Service
public class InboxService {

    private final TaskRepository tasks;
    private final NotificationRepository notifications;
    private final OutboxRepository outbox;
    private final PreferenceRepository preferences;
    private final ChannelRepository channels;
    private final EmailTemplateRepository templates;
    private final EmployeeRepository employees;
    private final String frontendUrl;

    InboxService(TaskRepository tasks, NotificationRepository notifications, OutboxRepository outbox,
                 PreferenceRepository preferences, ChannelRepository channels, EmailTemplateRepository templates,
                 EmployeeRepository employees, @Value("${app.frontend-url}") String frontendUrl) {
        this.tasks = tasks;
        this.notifications = notifications;
        this.outbox = outbox;
        this.preferences = preferences;
        this.channels = channels;
        this.templates = templates;
        this.employees = employees;
        this.frontendUrl = frontendUrl.replaceAll("/+$", "");
    }

    /** Builder-ish argument bag so call sites stay readable. */
    public record NewTask(UUID assigneeId, String assigneeRole, UUID subjectId, TaskType type, String title, String detail,
                          String link, String resourceType, UUID resourceId, LocalDate dueDate) {

        public static NewTask forPerson(UUID assigneeId, TaskType type, String title, String link, String resourceType,
                                        UUID resourceId, UUID subjectId) {
            return new NewTask(assigneeId, null, subjectId, type, title, null, link, resourceType, resourceId, null);
        }

        public static NewTask forRole(String role, TaskType type, String title, String link, String resourceType,
                                      UUID resourceId, UUID subjectId) {
            return new NewTask(null, role, subjectId, type, title, null, link, resourceType, resourceId, null);
        }

        public NewTask due(LocalDate date) {
            return new NewTask(assigneeId, assigneeRole, subjectId, type, title, detail, link, resourceType, resourceId, date);
        }

        public NewTask detail(String text) {
            return new NewTask(assigneeId, assigneeRole, subjectId, type, title, text, link, resourceType, resourceId, dueDate);
        }
    }

    public UUID task(NewTask t) {
        Task task = new Task();
        task.assigneeId = t.assigneeId();
        task.assigneeRole = t.assigneeRole();
        task.subjectId = t.subjectId();
        task.type = t.type();
        task.title = t.title();
        task.detail = t.detail();
        task.link = t.link();
        task.resourceType = t.resourceType();
        task.resourceId = t.resourceId();
        task.dueDate = t.dueDate();
        return tasks.save(task).getId();
    }

    /** Completes every open task for a resource (all holders of a shared task at once). */
    public void completeTasks(String resourceType, UUID resourceId) {
        completeTasks(resourceType, resourceId, null);
    }

    public void completeTasks(String resourceType, UUID resourceId, TaskType onlyType) {
        UUID by = currentUserId();
        Instant now = Instant.now();
        for (Task t : tasks.findByResourceTypeAndResourceIdAndDoneAtIsNull(resourceType, resourceId)) {
            if (onlyType == null || t.type == onlyType) {
                t.doneAt = now;
                t.doneBy = by;
            }
        }
    }

    /** For "at most once a day" reminders (PO-08, JB-04). */
    public boolean notifiedSince(UUID employeeId, Event event, String link, Instant since) {
        return notifications.existsByEmployeeIdAndTypeAndLinkAndCreatedAtAfter(employeeId, event.name(), link, since);
    }

    public boolean hasOpenTask(String resourceType, UUID resourceId) {
        return !tasks.findByResourceTypeAndResourceIdAndDoneAtIsNull(resourceType, resourceId).isEmpty();
    }

    /** In-app always; email/SMS per org channel and personal preference. */
    public void notify(Collection<UUID> employeeIds, Event event, String title, String body, String link) {
        if (employeeIds.isEmpty()) return;
        Set<UUID> ids = Set.copyOf(employeeIds);
        Map<UUID, Employee> people = employees.findByIdIn(ids).stream()
                .collect(Collectors.toMap(Employee::getId, Function.identity()));
        Channel channel = channels.findByEvent(event.name()).orElse(null);
        boolean email = event.locked || (channel != null ? channel.email : event.emailByDefault);
        boolean sms = channel != null ? channel.sms : event.smsByDefault;
        Map<UUID, Set<String>> optOut = preferences.findByEmployeeIdIn(ids).stream()
                .collect(Collectors.toMap(p -> p.employeeId, p -> Set.of(p.emailOff)));
        for (UUID id : ids) {
            Employee e = people.get(id);
            if (e == null) continue;
            Notification n = new Notification();
            n.employeeId = id;
            n.type = event.name();
            n.title = title;
            n.body = body;
            n.link = link;
            notifications.save(n);
            boolean optedOut = !event.locked && optOut.getOrDefault(id, Set.of()).contains(event.name());
            if (email && !optedOut) queueEmail(e, event, title, link);
            if (sms && e.getPhone() != null) queue("SMS", e.getPhone(), null, title + " " + url(link));
        }
    }

    public void notify(UUID employeeId, Event event, String title, String body, String link) {
        if (employeeId != null) notify(List.of(employeeId), event, title, body, link);
    }

    /** Email to an address that may not be an employee yet (invites, password reset). Works before sign-in too. */
    public void emailTo(UUID orgId, String address, String subject, String body) {
        OutboxMessage m = new OutboxMessage();
        m.assignOrg(orgId);
        m.channel = "EMAIL";
        m.recipient = address;
        m.subject = subject;
        m.body = body;
        outbox.save(m);
    }

    public String frontendUrl() {
        return frontendUrl;
    }

    String url(String link) {
        return link == null ? frontendUrl : frontendUrl + link;
    }

    /** Known variables only, values HTML-escaped (OR-09). */
    static String render(String template, Map<String, String> vars) {
        String out = template;
        for (var e : vars.entrySet()) {
            out = out.replace("{{" + e.getKey() + "}}", escape(e.getValue()));
        }
        return out;
    }

    static final List<String> VARIABLES = List.of("firstName", "title", "link");
    static final String DEFAULT_SUBJECT = "{{title}}";
    static final String DEFAULT_BODY = "Hello {{firstName}},\n\n{{title}}\n\nOpen the staff portal to see the details: {{link}}\n";

    private void queueEmail(Employee e, Event event, String title, String link) {
        var custom = templates.findByKey(event.name());
        Map<String, String> vars = Map.of("firstName", e.getFirstName(), "title", title, "link", url(link));
        String subject = render(custom.map(t -> t.subject).orElse(DEFAULT_SUBJECT), vars);
        String body = render(custom.map(t -> t.body).orElse(DEFAULT_BODY), vars);
        queue("EMAIL", e.getWorkEmail(), subject, body);
    }

    private void queue(String channel, String recipient, String subject, String body) {
        OutboxMessage m = new OutboxMessage();
        m.channel = channel;
        m.recipient = recipient;
        m.subject = subject;
        m.body = body;
        outbox.save(m);
    }

    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static UUID currentUserId() {
        try {
            return CurrentUser.get().userId();
        } catch (RuntimeException e) {
            return null;
        }
    }

    static Set<String> roleNames(CurrentUser u) {
        return Arrays.stream(u.roles().toArray()).map(Object::toString).collect(Collectors.toSet());
    }
}
