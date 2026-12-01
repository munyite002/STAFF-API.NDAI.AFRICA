package com.ndai.staff.review;

import com.ndai.staff.common.TenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

final class ReviewRecords {

    private ReviewRecords() {
    }

    /** Versioned; immutable once a cycle uses it (RV-07): saving then makes the next version in the same family. */
    @Entity(name = "ReviewTemplate")
    @Table(name = "review_templates")
    static class Template extends TenantEntity {
        @Column(name = "family_id", nullable = false, updatable = false)
        UUID familyId;
        @Column(nullable = false)
        int version;
        @Column(nullable = false)
        String name;
        @Column(name = "department_ids")
        String departmentIds;
        /** ReviewRules.Definition as JSON. */
        @Column(nullable = false)
        String definition;
        @Column(nullable = false)
        boolean active = true;
        @Column(nullable = false)
        boolean used;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    @Entity(name = "ReviewCycle")
    @Table(name = "review_cycles")
    static class Cycle extends TenantEntity {
        @Column(nullable = false)
        String name;
        /** MONTHLY, QUARTERLY, PROBATION, ANNUAL */
        @Column(nullable = false)
        String type;
        @Column(name = "period_start", nullable = false)
        LocalDate periodStart;
        @Column(name = "period_end", nullable = false)
        LocalDate periodEnd;
        @Column(name = "template_id", nullable = false)
        UUID templateId;
        @Column(name = "department_ids", nullable = false)
        String departmentIds;
        @Column(name = "due_date")
        LocalDate dueDate;
        @Column(name = "signoff_due_date")
        LocalDate signoffDueDate;
        /** DRAFT, OPEN, CLOSED */
        @Column(nullable = false)
        String status = "DRAFT";
        @Column(nullable = false)
        boolean calibration;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();

        List<UUID> departments() {
            return ids(departmentIds);
        }
    }

    @Entity(name = "Review")
    @Table(name = "reviews")
    static class Review extends TenantEntity {
        @Column(name = "cycle_id", nullable = false, updatable = false)
        UUID cycleId;
        @Column(name = "employee_id", nullable = false, updatable = false)
        UUID employeeId;
        @Column(name = "reviewer_id")
        UUID reviewerId;
        @Column(name = "template_id", nullable = false)
        UUID templateId;
        /** ReviewRules.Inputs as JSON. */
        String inputs;
        @Column(name = "attendance_override_reason")
        String attendanceOverrideReason;
        @Column(name = "attendance_provisional", nullable = false)
        boolean attendanceProvisional;
        /** Manual criterion scores, JSON {key: 1-5}. Derived values below are recomputed on every change. */
        @Column(nullable = false)
        String scores = "{}";
        @Column(name = "self_assessment")
        String selfAssessment;
        @Column(name = "attendance_score")
        Integer attendanceScore;
        @Column(name = "final_score")
        Integer finalScore;
        String rating;
        @Column(nullable = false)
        String flags = "[]";
        @Column(name = "manager_comments")
        String managerComments;
        @Column(name = "employee_comments")
        String employeeComments;
        @Column(name = "dispute_comment")
        String disputeComment;
        @Column(name = "follow_up_date")
        LocalDate followUpDate;
        /** DRAFT, SUBMITTED, HR_REVIEWED, SHARED, ACKNOWLEDGED, DISPUTED, SIGNED, CLOSED */
        @Column(nullable = false)
        String status = "DRAFT";
        /** APP or IMPORT */
        @Column(nullable = false)
        String source = "APP";
        @Column(name = "offline_signed", nullable = false)
        boolean offlineSigned;
        @Column(name = "content_hash")
        String contentHash;
        @Column(name = "attendance_changed", nullable = false)
        boolean attendanceChanged;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
        @Column(name = "updated_at", nullable = false)
        Instant updatedAt = Instant.now();
        @Version
        int version;
    }

    @Entity(name = "ReviewAction")
    @Table(name = "review_actions")
    static class Action extends TenantEntity {
        @Column(name = "review_id", nullable = false)
        UUID reviewId;
        @Column(nullable = false)
        String text;
        @Column(name = "owner_id")
        UUID ownerId;
        @Column(name = "due_date")
        LocalDate dueDate;
        @Column(name = "done_at")
        Instant doneAt;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    @Entity(name = "ReviewSignature")
    @Table(name = "review_signatures")
    static class Signature extends TenantEntity {
        @Column(name = "review_id", nullable = false)
        UUID reviewId;
        @Column(name = "signer_id", nullable = false)
        UUID signerId;
        /** REVIEWER or EMPLOYEE */
        @Column(nullable = false)
        String role;
        @Column(name = "typed_name", nullable = false)
        String typedName;
        @Column(name = "signed_at", nullable = false)
        Instant signedAt = Instant.now();
        String ip;
        @Column(name = "user_agent")
        String userAgent;
        @Column(name = "content_hash", nullable = false)
        String contentHash;
        @Column(name = "voided_at")
        Instant voidedAt;
    }

    /** RV-18: one row per (review, action), so re-imports and closes never repeat a PIP or warning. */
    @Entity(name = "ReviewEffect")
    @Table(name = "review_effects")
    static class Effect extends TenantEntity {
        @Column(name = "review_id", nullable = false)
        UUID reviewId;
        @Column(nullable = false)
        String action;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    interface TemplateRepo extends JpaRepository<Template, UUID> {
        @Query("select t from ReviewTemplate t where t.id = :id")
        Optional<Template> findInOrg(UUID id);

        List<Template> findAllByOrderByNameAscVersionDesc();

        @Query("select max(t.version) from ReviewTemplate t where t.familyId = :familyId")
        Integer maxVersion(UUID familyId);
    }

    interface CycleRepo extends JpaRepository<Cycle, UUID> {
        @Query("select c from ReviewCycle c where c.id = :id")
        Optional<Cycle> findInOrg(UUID id);

        List<Cycle> findAllByOrderByPeriodStartDesc();

        @Query("select c from ReviewCycle c where c.status <> 'DRAFT' and c.periodStart <= :to and c.periodEnd >= :from")
        List<Cycle> findOverlapping(LocalDate from, LocalDate to);
    }

    interface ReviewRepo extends JpaRepository<Review, UUID> {
        @Query("select r from Review r where r.id = :id")
        Optional<Review> findInOrg(UUID id);

        List<Review> findByCycleId(UUID cycleId);

        List<Review> findByCycleIdIn(Collection<UUID> cycleIds);

        Optional<Review> findByCycleIdAndEmployeeId(UUID cycleId, UUID employeeId);

        List<Review> findByEmployeeIdOrderByCreatedAtDesc(UUID employeeId);

        List<Review> findByStatusIn(Collection<String> statuses);
    }

    interface ActionRepo extends JpaRepository<Action, UUID> {
        List<Action> findByReviewIdOrderByCreatedAt(UUID reviewId);

        void deleteByReviewId(UUID reviewId);
    }

    interface SignatureRepo extends JpaRepository<Signature, UUID> {
        List<Signature> findByReviewIdOrderBySignedAt(UUID reviewId);
    }

    interface EffectRepo extends JpaRepository<Effect, UUID> {
        boolean existsByReviewIdAndAction(UUID reviewId, String action);
    }

    static List<UUID> ids(String csv) {
        if (csv == null || csv.isBlank()) return List.of();
        return Arrays.stream(csv.split(",")).map(String::trim).filter(s -> !s.isEmpty()).map(UUID::fromString).toList();
    }

    static String csv(Collection<UUID> ids) {
        return ids == null ? null : String.join(",", ids.stream().map(UUID::toString).toList());
    }
}
