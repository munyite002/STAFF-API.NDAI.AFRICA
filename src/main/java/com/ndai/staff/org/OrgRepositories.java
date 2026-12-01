package com.ndai.staff.org;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Small reference-data repositories, kept together. */
public final class OrgRepositories {

    private OrgRepositories() {
    }

    public interface DepartmentRepository extends JpaRepository<Department, UUID> {
        List<Department> findAllByOrderByName();
    }

    public interface PositionRepository extends JpaRepository<Position, UUID> {
        List<Position> findAllByOrderByTitle();
    }

    public interface LocationRepository extends JpaRepository<Location, UUID> {
        List<Location> findAllByOrderByName();
    }

    public interface HolidayRepository extends JpaRepository<Holiday, UUID> {
        /** Only confirmed holidays count for leave and attendance (OR-05). */
        @org.springframework.data.jpa.repository.Query(
                "select h from Holiday h where h.confirmed = true and h.date between :from and :to order by h.date")
        List<Holiday> findByDateBetweenOrderByDate(LocalDate from, LocalDate to);

        /** Every holiday in the range, confirmed or not, plus undated movable ones (for HR's list). */
        @org.springframework.data.jpa.repository.Query(
                "select h from Holiday h where (h.date between :from and :to) or (h.date is null and h.name like :yearSuffix) order by h.date nulls first, h.name")
        List<Holiday> findAllForYear(LocalDate from, LocalDate to, String yearSuffix);

        boolean existsByName(String name);

        boolean existsByDate(LocalDate date);
    }
}
