package com.ndai.staff.contract;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ContractRepository extends JpaRepository<Contract, UUID> {

    @Query("select c from Contract c where c.id = :id")
    Optional<Contract> findInOrg(UUID id);

    @Query("select c from Contract c where c.employeeId = :employeeId and c.current = true")
    Optional<Contract> findCurrent(UUID employeeId);

    List<Contract> findByCurrentTrue();

    List<Contract> findByEmployeeIdOrderByStartDateDesc(UUID employeeId);

    @Query("select c from Contract c where c.current = true and c.endDate between :from and :to order by c.endDate")
    List<Contract> findEndingBetween(LocalDate from, LocalDate to);
}
