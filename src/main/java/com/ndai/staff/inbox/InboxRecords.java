package com.ndai.staff.inbox;

import com.ndai.staff.common.TenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

final class InboxRecords {

    private InboxRecords() {
    }

    /** CO-02: one row per thing someone has to do. Completed in the transaction that resolves it. */
    @Entity(name = "Task")
    @Table(name = "tasks")
    static class Task extends TenantEntity {
        @Column(name = "assignee_id")
        UUID assigneeId;
        /** Shared role task (HR, ORG_ADMIN): shows to every holder, done for all when one acts (CO-03). */
        @Column(name = "assignee_role")
        String assigneeRole;
        @Column(name = "subject_id")
        UUID subjectId;
        @Enumerated(EnumType.STRING)
        @Column(nullable = false)
        TaskType type;
        @Column(nullable = false)
        String title;
        String detail;
        String link;
        @Column(name = "resource_type")
        String resourceType;
        @Column(name = "resource_id")
        UUID resourceId;
        @Column(name = "due_date")
        LocalDate dueDate;
        @Column(name = "done_at")
        Instant doneAt;
        @Column(name = "done_by")
        UUID doneBy;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    @Entity(name = "Notification")
    @Table(name = "notifications")
    static class Notification extends TenantEntity {
        @Column(name = "employee_id", nullable = false)
        UUID employeeId;
        @Column(nullable = false)
        String type;
        @Column(nullable = false)
        String title;
        String body;
        String link;
        @Column(name = "read_at")
        Instant readAt;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    /** Emails and SMS waiting to go. Sent after commit, retried with back-off; a failure never undoes the action (CO-05). */
    @Entity(name = "OutboxMessage")
    @Table(name = "outbox")
    static class OutboxMessage extends TenantEntity {
        @Column(nullable = false)
        String channel;
        @Column(nullable = false)
        String recipient;
        String subject;
        @Column(nullable = false)
        String body;
        @Column(nullable = false)
        String status = "PENDING";
        @Column(nullable = false)
        int attempts;
        @Column(name = "next_attempt_at", nullable = false)
        Instant nextAttemptAt = Instant.now();
        @Column(name = "last_error")
        String lastError;
        @Column(name = "sent_at")
        Instant sentAt;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    @Entity(name = "Preference")
    @Table(name = "notification_preferences")
    static class Preference extends TenantEntity {
        @Column(name = "employee_id", nullable = false)
        UUID employeeId;
        @JdbcTypeCode(SqlTypes.ARRAY)
        @Column(name = "email_off", nullable = false, columnDefinition = "text[]")
        String[] emailOff = new String[0];
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    @Entity(name = "Channel")
    @Table(name = "notification_channels")
    static class Channel extends TenantEntity {
        @Column(nullable = false)
        String event;
        @Column(nullable = false)
        boolean email;
        @Column(nullable = false)
        boolean sms;
    }

    @Entity(name = "EmailTemplate")
    @Table(name = "email_templates")
    static class EmailTemplate extends TenantEntity {
        @Column(nullable = false)
        String key;
        @Column(nullable = false)
        String subject;
        @Column(nullable = false)
        String body;
    }

    interface TaskRepository extends JpaRepository<Task, UUID> {
        @Query("""
                select t from Task t
                where (t.assigneeId = :me or t.assigneeRole in :roles)
                  and (t.subjectId is null or t.subjectId <> :me)
                  and ((:open = true and t.doneAt is null) or (:open = false and t.doneAt is not null))
                order by t.dueDate asc nulls last, t.createdAt desc""")
        List<Task> findMine(UUID me, Collection<String> roles, boolean open, Pageable pageable);

        @Query("""
                select count(t) from Task t
                where (t.assigneeId = :me or t.assigneeRole in :roles)
                  and (t.subjectId is null or t.subjectId <> :me) and t.doneAt is null""")
        long countOpen(UUID me, Collection<String> roles);

        List<Task> findByResourceTypeAndResourceIdAndDoneAtIsNull(String resourceType, UUID resourceId);

        @Query("select t from Task t where t.id = :id")
        Optional<Task> findInOrg(UUID id);
    }

    interface NotificationRepository extends JpaRepository<Notification, UUID> {
        @Query("""
                select n from Notification n where n.employeeId = :employeeId
                  and n.createdAt < :before order by n.createdAt desc""")
        List<Notification> page(UUID employeeId, Instant before, Pageable pageable);

        long countByEmployeeIdAndReadAtIsNull(UUID employeeId);

        List<Notification> findByEmployeeIdAndReadAtIsNull(UUID employeeId);

        List<Notification> findByEmployeeIdAndIdIn(UUID employeeId, Collection<UUID> ids);

        boolean existsByEmployeeIdAndTypeAndLinkAndCreatedAtAfter(UUID employeeId, String type, String link, Instant after);
    }

    interface OutboxRepository extends JpaRepository<OutboxMessage, UUID> {
        List<OutboxMessage> findTop50ByStatusAndNextAttemptAtBeforeOrderByCreatedAt(String status, Instant now);
    }

    interface PreferenceRepository extends JpaRepository<Preference, UUID> {
        Optional<Preference> findByEmployeeId(UUID employeeId);

        List<Preference> findByEmployeeIdIn(Collection<UUID> employeeIds);
    }

    interface ChannelRepository extends JpaRepository<Channel, UUID> {
        List<Channel> findAllByOrderByEvent();

        Optional<Channel> findByEvent(String event);
    }

    interface EmailTemplateRepository extends JpaRepository<EmailTemplate, UUID> {
        Optional<EmailTemplate> findByKey(String key);
    }
}
