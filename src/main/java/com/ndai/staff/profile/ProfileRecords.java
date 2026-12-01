package com.ndai.staff.profile;

import com.ndai.staff.common.FieldCrypto;
import com.ndai.staff.common.TenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public final class ProfileRecords {

    private ProfileRecords() {
    }

    /** Statutory ids and payout details. Locked columns are AES-256-GCM encrypted at rest (PR-05). */
    @Entity(name = "Statutory")
    @Table(name = "employee_statutory")
    public static class Statutory extends TenantEntity {
        @Column(name = "employee_id", nullable = false, updatable = false)
        UUID employeeId;
        @Column(name = "id_type")
        String idType;
        @Convert(converter = FieldCrypto.Encrypted.class)
        @Column(name = "national_id")
        String nationalId;
        @Convert(converter = FieldCrypto.Encrypted.class)
        @Column(name = "kra_pin")
        String kraPin;
        @Convert(converter = FieldCrypto.Encrypted.class)
        @Column(name = "nssf_no")
        String nssfNo;
        @Convert(converter = FieldCrypto.Encrypted.class)
        @Column(name = "sha_no")
        String shaNo;
        @Convert(converter = FieldCrypto.Encrypted.class)
        @Column(name = "nita_no")
        String nitaNo;
        @Column(name = "payout_method")
        String payoutMethod;
        @Column(name = "bank_name")
        String bankName;
        @Column(name = "bank_branch")
        String bankBranch;
        @Convert(converter = FieldCrypto.Encrypted.class)
        @Column(name = "bank_account")
        String bankAccount;
        @Convert(converter = FieldCrypto.Encrypted.class)
        @Column(name = "mpesa_number")
        String mpesaNumber;
        @Column(name = "updated_at", nullable = false)
        Instant updatedAt = Instant.now();

        public boolean hasIds() {
            return nationalId != null && kraPin != null;
        }

        public boolean hasPayout() {
            return "BANK".equals(payoutMethod) ? bankAccount != null : "MPESA".equals(payoutMethod) && mpesaNumber != null;
        }

        public void clear() {
            nationalId = kraPin = nssfNo = shaNo = nitaNo = bankAccount = mpesaNumber = null;
            bankName = bankBranch = payoutMethod = idType = null;
            updatedAt = Instant.now();
        }
    }

    /** PE-15/PE-16: old and new values are both encrypted. */
    @Entity(name = "ChangeRequest")
    @Table(name = "profile_change_requests")
    static class ChangeRequest extends TenantEntity {
        @Column(name = "employee_id", nullable = false)
        UUID employeeId;
        @Column(nullable = false)
        String field;
        @Convert(converter = FieldCrypto.Encrypted.class)
        @Column(name = "old_value")
        String oldValue;
        @Convert(converter = FieldCrypto.Encrypted.class)
        @Column(name = "new_value", nullable = false)
        String newValue;
        @Column(nullable = false)
        String status = "PENDING";
        String comment;
        @Column(name = "reviewed_by")
        UUID reviewedBy;
        @Column(name = "reviewed_at")
        Instant reviewedAt;
        @Column(name = "created_at", nullable = false, updatable = false)
        Instant createdAt = Instant.now();
    }

    public interface StatutoryRepository extends JpaRepository<Statutory, UUID> {
        @Query("select s from Statutory s where s.employeeId = :employeeId")
        Optional<Statutory> findByEmployee(UUID employeeId);
    }

    interface ChangeRequestRepository extends JpaRepository<ChangeRequest, UUID> {
        @Query("select c from ChangeRequest c where c.id = :id")
        Optional<ChangeRequest> findInOrg(UUID id);

        List<ChangeRequest> findByEmployeeIdOrderByCreatedAtDesc(UUID employeeId);

        List<ChangeRequest> findByStatusOrderByCreatedAt(String status);
    }
}
