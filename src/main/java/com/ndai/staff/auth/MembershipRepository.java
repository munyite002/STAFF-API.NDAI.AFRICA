package com.ndai.staff.auth;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Memberships are global: every query here must filter by organization itself. */
public interface MembershipRepository extends JpaRepository<Membership, UUID> {

    List<Membership> findByUserIdAndActiveTrue(UUID userId);

    List<Membership> findByOrgIdOrderByCreatedAt(UUID orgId);

    Optional<Membership> findByIdAndOrgId(UUID id, UUID orgId);

    Optional<Membership> findByOrgIdAndEmployeeId(UUID orgId, UUID employeeId);

    Optional<Membership> findByOrgIdAndUserId(UUID orgId, UUID userId);
}
