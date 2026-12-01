package com.ndai.staff.leave;

import com.ndai.staff.leave.LeaveRecords.Approval;
import com.ndai.staff.leave.LeaveRecords.LedgerEntry;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public final class LeaveRepositories {

    private LeaveRepositories() {
    }

    interface LeaveTypeRepository extends JpaRepository<LeaveType, UUID> {
        List<LeaveType> findAllByOrderByName();

        List<LeaveType> findByActiveTrueOrderByName();
    }

    public interface LeaveRequestRepository extends JpaRepository<LeaveRequest, UUID> {

        @Query("select r from LeaveRequest r where r.id = :id")
        java.util.Optional<LeaveRequest> findInOrg(UUID id);

        List<LeaveRequest> findByEmployeeIdOrderByStartDateDesc(UUID employeeId);

        List<LeaveRequest> findByEmployeeIdInOrderByStartDateDesc(Collection<UUID> employeeIds);

        List<LeaveRequest> findByStatusOrderByCreatedAt(LeaveRequest.Status status);

        List<LeaveRequest> findAllByOrderByStartDateDesc();

        List<LeaveRequest> findByEmployeeIdAndStatus(UUID employeeId, LeaveRequest.Status status);

        @Query("""
                select count(r) > 0 from LeaveRequest r
                where r.employeeId = :employeeId and r.id <> :excludeId and r.status in :statuses
                  and r.startDate <= :end and r.endDate >= :start""")
        boolean overlaps(UUID employeeId, UUID excludeId, Collection<LeaveRequest.Status> statuses, LocalDate start,
                         LocalDate end);

        /** Leave touching [from, to] for these people, for attendance and calendars. */
        @Query("""
                select r from LeaveRequest r
                where r.employeeId in :employeeIds and r.status in :statuses and r.startDate <= :to and r.endDate >= :from""")
        List<LeaveRequest> findInRange(Collection<UUID> employeeIds, Collection<LeaveRequest.Status> statuses,
                                       LocalDate from, LocalDate to);
    }

    interface LedgerRepository extends JpaRepository<LedgerEntry, UUID> {

        List<LedgerEntry> findByEmployeeIdOrderByCreatedAt(UUID employeeId);

        List<LedgerEntry> findByEmployeeIdAndLeaveTypeIdOrderByCreatedAt(UUID employeeId, UUID leaveTypeId);

        /** LV-03/LV-04: monthly accrual, idempotent through uk_leave_ledger_accrual. Joined after the 15th earns nothing. */
        @Modifying
        @Query(value = """
                insert into leave_ledger (id, organization_id, employee_id, leave_type_id, entry_type, days, period, reason, created_at)
                select gen_random_uuid(), e.organization_id, e.id, t.id, 'ACCRUAL', t.monthly_accrual, :period, 'Monthly accrual', now()
                from employees e
                join leave_types t on t.organization_id = e.organization_id
                where e.organization_id = :orgId and e.deleted_at is null
                  and t.active and t.monthly_accrual is not null
                  and e.status in ('PROBATION', 'ACTIVE', 'ON_NOTICE')
                  and e.start_date <= :joinedBy
                on conflict do nothing""", nativeQuery = true)
        int accrue(UUID orgId, String period, LocalDate joinedBy);

        /** Yearly grants (sick, compassionate), once per person, type and year. */
        @Modifying
        @Query(value = """
                insert into leave_ledger (id, organization_id, employee_id, leave_type_id, entry_type, days, period, reason, created_at)
                select gen_random_uuid(), e.organization_id, e.id, t.id, 'GRANT', t.yearly_grant, :year, 'Yearly grant', now()
                from employees e
                join leave_types t on t.organization_id = e.organization_id
                where e.organization_id = :orgId and e.deleted_at is null
                  and t.active and t.yearly_grant is not null
                  and e.status in ('PROBATION', 'ACTIVE', 'ON_NOTICE')
                on conflict do nothing""", nativeQuery = true)
        int grant(UUID orgId, String year);
    }

    interface ApprovalRepository extends JpaRepository<Approval, UUID> {
        List<Approval> findByRequestIdOrderByDecidedAt(UUID requestId);
    }
}
