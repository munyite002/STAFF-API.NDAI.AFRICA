package com.ndai.staff.employee;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface EmployeeRepository extends JpaRepository<Employee, UUID>, JpaSpecificationExecutor<Employee> {

    /** Tenant-filtered lookup by id (a JPQL query, so the org filter always applies). */
    @Query("select e from Employee e where e.id = :id")
    Optional<Employee> findInOrg(UUID id);

    /** Serializes writes that depend on this employee's data (leave balance checks, LV-13). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from Employee e where e.id = :id")
    Optional<Employee> findLocked(UUID id);

    List<Employee> findByManagerId(UUID managerId);

    List<Employee> findByDepartmentId(UUID departmentId);

    List<Employee> findByStatusNotOrderByFirstName(EmployeeStatus status);

    List<Employee> findByIdIn(Collection<UUID> ids);

    boolean existsByManagerIdAndStatusNot(UUID managerId, EmployeeStatus status);
}
