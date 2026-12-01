package com.ndai.staff.employee;

import com.ndai.staff.common.TenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.SQLRestriction;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Entity
@Table(name = "employees")
@SQLRestriction("deleted_at is null")
public class Employee extends TenantEntity {

    @Column(name = "employee_number", nullable = false, updatable = false)
    private String employeeNumber;

    @Column(name = "first_name", nullable = false)
    private String firstName;

    @Column(name = "middle_name")
    private String middleName;

    @Column(name = "last_name", nullable = false)
    private String lastName;

    @Column(name = "preferred_name")
    private String preferredName;

    @Column(name = "work_email", nullable = false)
    private String workEmail;

    @Column(name = "personal_email")
    private String personalEmail;

    private String phone;
    private String gender;

    @Column(name = "date_of_birth")
    private LocalDate dateOfBirth;

    private String nationality;

    @Column(name = "department_id")
    private UUID departmentId;

    @Column(name = "position_id")
    private UUID positionId;

    @Column(name = "manager_id")
    private UUID managerId;

    @Column(name = "location_id")
    private UUID locationId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private EmployeeStatus status;

    @Column(name = "start_date", nullable = false)
    private LocalDate startDate;

    @Column(name = "last_working_day")
    private LocalDate lastWorkingDay;

    @Column(name = "show_birthday", nullable = false)
    private boolean showBirthday = true;

    private String bio;

    private String address;
    private String county;
    private String skills;
    private String linkedin;

    @Column(name = "tshirt_size")
    private String tshirtSize;

    @Column(name = "dietary_notes")
    private String dietaryNotes;

    @Column(name = "photo_file_id")
    private UUID photoFileId;

    @Column(name = "anonymized_at")
    private Instant anonymizedAt;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    @Version
    private int version;

    protected Employee() {
    }

    public Employee(String employeeNumber, String firstName, String lastName, String workEmail, LocalDate startDate,
                    EmployeeStatus status) {
        this.employeeNumber = employeeNumber;
        this.firstName = firstName;
        this.lastName = lastName;
        this.workEmail = workEmail.trim().toLowerCase();
        this.startDate = startDate;
        this.status = status;
    }

    @PreUpdate
    void touch() {
        updatedAt = Instant.now();
    }

    public String fullName() {
        return Stream.of(firstName, middleName, lastName).filter(s -> s != null && !s.isBlank())
                .collect(Collectors.joining(" "));
    }

    public String displayName() {
        return (preferredName != null && !preferredName.isBlank() ? preferredName : firstName) + " " + lastName;
    }

    /** Employed on that date (D-05), from start date and last working day. */
    public boolean employedOn(LocalDate date) {
        if (status == EmployeeStatus.ONBOARDING || date.isBefore(startDate)) return false;
        return lastWorkingDay == null || !date.isAfter(lastWorkingDay);
    }

    public void softDelete() {
        deletedAt = Instant.now();
    }

    public String getEmployeeNumber() { return employeeNumber; }
    public String getFirstName() { return firstName; }
    public void setFirstName(String v) { this.firstName = v; }
    public String getMiddleName() { return middleName; }
    public void setMiddleName(String v) { this.middleName = v; }
    public String getLastName() { return lastName; }
    public void setLastName(String v) { this.lastName = v; }
    public String getPreferredName() { return preferredName; }
    public void setPreferredName(String v) { this.preferredName = v; }
    public String getWorkEmail() { return workEmail; }
    public void setWorkEmail(String v) { this.workEmail = v.trim().toLowerCase(); }
    public String getPersonalEmail() { return personalEmail; }
    public void setPersonalEmail(String v) { this.personalEmail = v; }
    public String getPhone() { return phone; }
    public void setPhone(String v) { this.phone = v; }
    public String getGender() { return gender; }
    public void setGender(String v) { this.gender = v; }
    public LocalDate getDateOfBirth() { return dateOfBirth; }
    public void setDateOfBirth(LocalDate v) { this.dateOfBirth = v; }
    public String getNationality() { return nationality; }
    public void setNationality(String v) { this.nationality = v; }
    public UUID getDepartmentId() { return departmentId; }
    public void setDepartmentId(UUID v) { this.departmentId = v; }
    public UUID getPositionId() { return positionId; }
    public void setPositionId(UUID v) { this.positionId = v; }
    public UUID getManagerId() { return managerId; }
    public void setManagerId(UUID v) { this.managerId = v; }
    public UUID getLocationId() { return locationId; }
    public void setLocationId(UUID v) { this.locationId = v; }
    public EmployeeStatus getStatus() { return status; }
    void setStatus(EmployeeStatus v) { this.status = v; }
    public LocalDate getStartDate() { return startDate; }
    public void setStartDate(LocalDate v) { this.startDate = v; }
    public LocalDate getLastWorkingDay() { return lastWorkingDay; }
    void setLastWorkingDay(LocalDate v) { this.lastWorkingDay = v; }
    public boolean isShowBirthday() { return showBirthday; }
    public void setShowBirthday(boolean v) { this.showBirthday = v; }
    public String getBio() { return bio; }
    public void setBio(String v) { this.bio = v; }
    public int getVersion() { return version; }
    public String getAddress() { return address; }
    public void setAddress(String v) { this.address = v; }
    public String getCounty() { return county; }
    public void setCounty(String v) { this.county = v; }
    public String getSkills() { return skills; }
    public void setSkills(String v) { this.skills = v; }
    public String getLinkedin() { return linkedin; }
    public void setLinkedin(String v) { this.linkedin = v; }
    public String getTshirtSize() { return tshirtSize; }
    public void setTshirtSize(String v) { this.tshirtSize = v; }
    public String getDietaryNotes() { return dietaryNotes; }
    public void setDietaryNotes(String v) { this.dietaryNotes = v; }
    public UUID getPhotoFileId() { return photoFileId; }
    public void setPhotoFileId(UUID v) { this.photoFileId = v; }
    public Instant getAnonymizedAt() { return anonymizedAt; }

    /** PR-08: clears identity and contact; keeps dated facts (start, status, department) that reports need. */
    public void anonymize() {
        firstName = "Former";
        middleName = null;
        lastName = "employee " + employeeNumber;
        preferredName = null;
        workEmail = "anonymized-" + getId() + "@invalid";
        personalEmail = null;
        phone = null;
        gender = null;
        dateOfBirth = null;
        nationality = null;
        bio = null;
        address = null;
        county = null;
        skills = null;
        linkedin = null;
        tshirtSize = null;
        dietaryNotes = null;
        photoFileId = null;
        showBirthday = false;
        anonymizedAt = Instant.now();
    }
}
