package com.ndai.staff.documents;

import com.ndai.staff.common.TenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import org.hibernate.annotations.SQLRestriction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Entity
@Table(name = "employee_documents")
@SQLRestriction("deleted_at is null")
public class EmployeeDocument extends TenantEntity {

    public enum Category {
        CONTRACT, ID_COPY, KRA_PIN, ACADEMIC(true), PROFESSIONAL(true), GOOD_CONDUCT, MEDICAL, OFFER_LETTER,
        CONFIRMATION_LETTER, WARNING_LETTER, REVIEW(true), RECOGNITION_LETTER(true), EXIT, OTHER(true);

        /** Categories that hold many files add instead of versioning (DO-06). */
        public final boolean many;

        Category() {
            this(false);
        }

        Category(boolean many) {
            this.many = many;
        }
    }

    @Column(name = "employee_id", nullable = false, updatable = false)
    UUID employeeId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    Category category;
    @Column(nullable = false)
    String title;
    @Column(name = "file_id", nullable = false)
    UUID fileId;
    @Column(nullable = false)
    int version = 1;
    @Column(name = "issue_date")
    LocalDate issueDate;
    @Column(name = "expiry_date")
    LocalDate expiryDate;
    @Column(nullable = false)
    boolean confidential;
    @Column(name = "visible_to_employee", nullable = false)
    boolean visibleToEmployee = true;
    @Column(name = "uploaded_by")
    UUID uploadedBy;
    @Column(name = "deleted_at")
    Instant deletedAt;
    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt = Instant.now();

    public UUID getEmployeeId() { return employeeId; }
    public Category getCategory() { return category; }
    public UUID getFileId() { return fileId; }

    interface Repo extends JpaRepository<EmployeeDocument, UUID> {
        @Query("select d from EmployeeDocument d where d.id = :id")
        Optional<EmployeeDocument> findInOrg(UUID id);

        List<EmployeeDocument> findByEmployeeIdOrderByCategoryAscVersionDesc(UUID employeeId);

        List<EmployeeDocument> findByEmployeeIdAndCategoryOrderByVersionDesc(UUID employeeId, Category category);

        List<EmployeeDocument> findByExpiryDateBetweenOrderByExpiryDate(LocalDate from, LocalDate to);

        List<EmployeeDocument> findAllByOrderByEmployeeId();
    }
}
