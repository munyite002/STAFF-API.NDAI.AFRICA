package com.ndai.staff.employee;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ndai.staff.employee.EmployeeChildren.EmergencyContact;
import com.ndai.staff.employee.EmployeeChildren.NextOfKin;
import com.ndai.staff.employee.EmployeeChildren.StatusChange;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Past;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class EmployeeDtos {

    private EmployeeDtos() {
    }

    record CreateEmployeeRequest(
            @NotBlank @Size(max = 80) String firstName,
            @Size(max = 80) String middleName,
            @NotBlank @Size(max = 80) String lastName,
            @Size(max = 80) String preferredName,
            @NotBlank @Email @Size(max = 255) String workEmail,
            @Email @Size(max = 255) String personalEmail,
            String phone,
            @Size(max = 20) String gender,
            @Past LocalDate dateOfBirth,
            @Size(max = 60) String nationality,
            UUID departmentId, UUID positionId, UUID managerId, UUID locationId,
            @NotNull LocalDate startDate,
            /** ONBOARDING (default), PROBATION or ACTIVE for people already working here. */
            EmployeeStatus status,
            Boolean showBirthday,
            @Size(max = 2000) String bio,
            @Size(max = 255) String address,
            @Size(max = 60) String county,
            @Size(max = 500) String skills,
            @Size(max = 255) String linkedin,
            @Size(max = 10) String tshirtSize,
            @Size(max = 255) String dietaryNotes) {
    }

    /** Send only the fields that change. Status changes go through POST /employees/{id}/status. */
    record UpdateEmployeeRequest(
            @Size(min = 1, max = 80) String firstName,
            @Size(max = 80) String middleName,
            @Size(min = 1, max = 80) String lastName,
            @Size(max = 80) String preferredName,
            @Email @Size(max = 255) String workEmail,
            @Email @Size(max = 255) String personalEmail,
            String phone,
            @Size(max = 20) String gender,
            @Past LocalDate dateOfBirth,
            @Size(max = 60) String nationality,
            UUID departmentId, UUID positionId, UUID managerId, UUID locationId,
            LocalDate startDate,
            Boolean showBirthday,
            @Size(max = 2000) String bio,
            @Size(max = 255) String address,
            @Size(max = 60) String county,
            @Size(max = 500) String skills,
            @Size(max = 255) String linkedin,
            @Size(max = 10) String tshirtSize,
            @Size(max = 255) String dietaryNotes,
            /** Optional: the version you loaded. A mismatch returns 409 STALE_VERSION. */
            Integer version) {
    }

    /** What an employee may change on their own profile directly (PE-14). Legal name and ids go through change requests. */
    record MyProfileRequest(@Size(max = 80) String preferredName, @Email @Size(max = 255) String personalEmail,
                            String phone, Boolean showBirthday, @Size(max = 2000) String bio,
                            @Size(max = 255) String address, @Size(max = 60) String county,
                            @Size(max = 500) String skills, @Size(max = 255) String linkedin,
                            @Size(max = 10) String tshirtSize, @Size(max = 255) String dietaryNotes) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record EmployeeResponse(UUID id, String employeeNumber, String firstName, String middleName, String lastName,
                                   String preferredName, String fullName, String workEmail, String personalEmail,
                                   String phone, String gender, LocalDate dateOfBirth, String nationality,
                                   UUID departmentId, UUID positionId, UUID managerId, UUID locationId,
                                   EmployeeStatus status, LocalDate startDate, LocalDate lastWorkingDay,
                                   boolean showBirthday, String bio, String address, String county, String skills,
                                   String linkedin, String tshirtSize, String dietaryNotes, boolean hasPhoto,
                                   int version) {

        /** Private details (date of birth, personal contact) only for HR, Org Admin and self (PE-21). */
        static EmployeeResponse of(Employee e, boolean withPrivate) {
            return new EmployeeResponse(e.getId(), e.getEmployeeNumber(), e.getFirstName(), e.getMiddleName(),
                    e.getLastName(), e.getPreferredName(), e.fullName(), e.getWorkEmail(),
                    withPrivate ? e.getPersonalEmail() : null, e.getPhone(), withPrivate ? e.getGender() : null,
                    withPrivate ? e.getDateOfBirth() : null, e.getNationality(), e.getDepartmentId(), e.getPositionId(),
                    e.getManagerId(), e.getLocationId(), e.getStatus(), e.getStartDate(), e.getLastWorkingDay(),
                    e.isShowBirthday(), e.getBio(), withPrivate ? e.getAddress() : null, e.getCounty(), e.getSkills(),
                    e.getLinkedin(), e.getTshirtSize(), withPrivate ? e.getDietaryNotes() : null,
                    e.getPhotoFileId() != null, e.getVersion());
        }
    }

    /** Directory card, visible to everyone in the org. Birthday is MM-DD and only if shown. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DirectoryCard(UUID id, String fullName, String preferredName, UUID departmentId, UUID positionId,
                                String workEmail, String phone, UUID managerId, String birthday, LocalDate startDate,
                                boolean hasPhoto) {
        public static DirectoryCard of(Employee e) {
            String birthday = e.isShowBirthday() && e.getDateOfBirth() != null
                    ? "%02d-%02d".formatted(e.getDateOfBirth().getMonthValue(), e.getDateOfBirth().getDayOfMonth()) : null;
            return new DirectoryCard(e.getId(), e.fullName(), e.getPreferredName(), e.getDepartmentId(),
                    e.getPositionId(), e.getWorkEmail(), e.getPhone(), e.getManagerId(), birthday, e.getStartDate(),
                    e.getPhotoFileId() != null);
        }
    }

    record OrgChartNode(UUID id, String name, UUID managerId, UUID departmentId, UUID positionId) {
        static OrgChartNode of(Employee e) {
            return new OrgChartNode(e.getId(), e.displayName(), e.getManagerId(), e.getDepartmentId(), e.getPositionId());
        }
    }

    public record StatusChangeRequest(@NotNull EmployeeStatus status, LocalDate effectiveDate,
                                      /** Required for ON_NOTICE and EXITED. */ LocalDate lastWorkingDay,
                                      @NotBlank @Size(min = 3, max = 500) String reason) {
    }

    record StatusChangeResponse(UUID id, EmployeeStatus fromStatus, EmployeeStatus toStatus, LocalDate effectiveDate,
                                String reason, UUID actorId, Instant createdAt) {
        static StatusChangeResponse of(StatusChange s) {
            return new StatusChangeResponse(s.getId(), s.fromStatus, s.toStatus, s.effectiveDate, s.reason, s.actorId,
                    s.createdAt);
        }
    }

    record EmergencyContactRequest(@NotBlank @Size(max = 120) String name, @NotBlank @Size(max = 60) String relationship,
                                   @NotBlank String phone, String altPhone, boolean primary) {
    }

    record EmergencyContactResponse(UUID id, String name, String relationship, String phone, String altPhone,
                                    boolean primary) {
        static EmergencyContactResponse of(EmergencyContact c) {
            return new EmergencyContactResponse(c.getId(), c.name, c.relationship, c.phone, c.altPhone, c.primary);
        }
    }

    record NextOfKinItem(@NotBlank @Size(max = 120) String name, @NotBlank @Size(max = 60) String relationship,
                         String phone,
                         @NotNull @DecimalMin(value = "0.01") @DecimalMax("100") BigDecimal sharePct) {
        static NextOfKinItem of(NextOfKin k) {
            return new NextOfKinItem(k.name, k.relationship, k.phone, k.sharePct);
        }
    }

    record NextOfKinRequest(@NotNull @Valid List<NextOfKinItem> items) {
    }

    record CompletenessItem(String key, boolean done) {
    }

    /** PE-20: eight equal items. */
    record Completeness(int pct, List<CompletenessItem> items) {
    }

    /** Header, snapshot and completeness for the person page, plus which tabs the caller may open. */
    record Summary(EmployeeResponse employee, String departmentName, String positionTitle, String managerName,
                   Completeness completeness, List<String> tabs) {
    }
}
