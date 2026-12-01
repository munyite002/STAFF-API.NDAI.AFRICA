package com.ndai.staff.auth;

import com.ndai.staff.security.Role;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** User in an org, with roles. Global table (no @TenantId): login reads it before an org is chosen. */
@Entity
@Table(name = "memberships")
public class Membership {

    @Id
    @GeneratedValue
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "organization_id", nullable = false)
    private UUID orgId;

    @Column(name = "employee_id")
    private UUID employeeId;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false, columnDefinition = "text[]")
    private String[] roles;

    @Column(nullable = false)
    private boolean active = true;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    protected Membership() {
    }

    public Membership(UUID userId, UUID orgId, UUID employeeId, Collection<Role> roles) {
        this.userId = userId;
        this.orgId = orgId;
        this.employeeId = employeeId;
        setRoles(roles);
    }

    public Set<Role> roles() {
        return Arrays.stream(roles).map(Role::valueOf).collect(Collectors.toCollection(() -> EnumSet.noneOf(Role.class)));
    }

    public void setRoles(Collection<Role> roles) {
        Set<Role> all = EnumSet.of(Role.EMPLOYEE);
        all.addAll(roles);
        this.roles = all.stream().map(Role::name).toArray(String[]::new);
    }

    public UUID getId() { return id; }
    public UUID getUserId() { return userId; }
    public UUID getOrgId() { return orgId; }
    public UUID getEmployeeId() { return employeeId; }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }
}
