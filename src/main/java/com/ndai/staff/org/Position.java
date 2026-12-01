package com.ndai.staff.org;

import com.ndai.staff.common.TenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "positions")
public class Position extends TenantEntity {

    @Column(nullable = false)
    private String title;

    @Column(name = "department_id")
    private UUID departmentId;

    private String grade;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    protected Position() {
    }

    public Position(String title) {
        this.title = title;
    }

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public UUID getDepartmentId() { return departmentId; }
    public void setDepartmentId(UUID departmentId) { this.departmentId = departmentId; }
    public String getGrade() { return grade; }
    public void setGrade(String grade) { this.grade = grade; }
}
