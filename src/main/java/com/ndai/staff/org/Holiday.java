package com.ndai.staff.org;

import com.ndai.staff.common.TenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.LocalDate;

@Entity
@Table(name = "holidays")
public class Holiday extends TenantEntity {

    /** Null for a movable holiday (Easter, Idd) that HR hasn't confirmed yet. */
    private LocalDate date;

    @Column(nullable = false)
    private boolean confirmed = true;

    @Column(nullable = false)
    private String name;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    protected Holiday() {
    }

    public Holiday(LocalDate date, String name) {
        this.date = date;
        this.name = name;
    }

    public LocalDate getDate() { return date; }
    public boolean isConfirmed() { return confirmed; }
    public void setConfirmed(boolean v) { this.confirmed = v; }
    public void setDate(LocalDate date) { this.date = date; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
}
