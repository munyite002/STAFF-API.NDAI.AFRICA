package com.ndai.staff.org;

import com.ndai.staff.common.TenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "locations")
public class Location extends TenantEntity {

    @Column(nullable = false)
    private String name;

    private String address;

    /** Geofence and IP allowlist for clock-in, checked only when requireCheck is on (AT-03). */
    java.math.BigDecimal lat;
    java.math.BigDecimal lng;
    @Column(name = "radius_m")
    Integer radiusM;
    @Column(name = "ip_allowlist")
    String ipAllowlist;
    @Column(name = "require_check", nullable = false)
    boolean requireCheck;

    public java.math.BigDecimal getLat() { return lat; }
    public java.math.BigDecimal getLng() { return lng; }
    public Integer getRadiusM() { return radiusM; }
    public String getIpAllowlist() { return ipAllowlist; }
    public boolean isRequireCheck() { return requireCheck; }

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    protected Location() {
    }

    public Location(String name) {
        this.name = name;
    }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getAddress() { return address; }
    public void setAddress(String address) { this.address = address; }
}
