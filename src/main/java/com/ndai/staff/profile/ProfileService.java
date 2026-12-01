package com.ndai.staff.profile;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ndai.staff.audit.AuditService;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.FieldCrypto;
import com.ndai.staff.common.PhoneNumbers;
import com.ndai.staff.common.RateLimiter;
import com.ndai.staff.employee.Employee;
import com.ndai.staff.employee.EmployeeRepository;
import com.ndai.staff.employee.EmployeeService;
import com.ndai.staff.inbox.InboxService;
import com.ndai.staff.inbox.InboxService.NewTask;
import com.ndai.staff.inbox.TaskType;
import com.ndai.staff.profile.ProfileRecords.ChangeRequest;
import com.ndai.staff.profile.ProfileRecords.ChangeRequestRepository;
import com.ndai.staff.profile.ProfileRecords.Statutory;
import com.ndai.staff.profile.ProfileRecords.StatutoryRepository;
import com.ndai.staff.security.CurrentUser;
import com.ndai.staff.security.Role;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
class ProfileService {

    /** Fields an employee can't edit directly: they ask, HR approves (PE-15). */
    enum Field {
        FIRST_NAME(false), MIDDLE_NAME(false), LAST_NAME(false), DATE_OF_BIRTH(false),
        ID_TYPE(false), NATIONAL_ID(true), KRA_PIN(true), NSSF_NO(true), SHA_NO(true), NITA_NO(true),
        PAYOUT_METHOD(false), BANK_NAME(false), BANK_BRANCH(false), BANK_ACCOUNT(true), MPESA_NUMBER(true);

        /** Shown masked in responses. */
        final boolean secret;

        Field(boolean secret) {
            this.secret = secret;
        }
    }

    private static final Set<Field> PAYOUT_FIELDS = Set.of(Field.PAYOUT_METHOD, Field.BANK_NAME, Field.BANK_BRANCH,
            Field.BANK_ACCOUNT, Field.MPESA_NUMBER);
    private static final java.util.regex.Pattern KRA_PIN = java.util.regex.Pattern.compile("^[A-Z]\\d{9}[A-Z]$");
    private static final java.util.regex.Pattern NATIONAL_ID = java.util.regex.Pattern.compile("^\\d{7,9}$");

    record StatutoryRequest(@Pattern(regexp = "NATIONAL_ID|PASSPORT|ALIEN_ID") String idType, String nationalId,
                            String kraPin, String nssfNo, String shaNo, String nitaNo,
                            @Pattern(regexp = "BANK|MPESA") String payoutMethod, @Size(max = 120) String bankName,
                            @Size(max = 120) String bankBranch, String bankAccount, String mpesaNumber) {
    }

    /** Masked: last four characters only (PE-22). Use reveal for one full value. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record StatutoryResponse(UUID employeeId, String idType, String nationalId, String kraPin, String nssfNo,
                             String shaNo, String nitaNo, String payoutMethod, String bankName, String bankBranch,
                             String bankAccount, String mpesaNumber, Instant updatedAt) {
    }

    record RevealRequest(@NotNull Field field) {
    }

    record RevealResponse(Field field, String value) {
    }

    record ChangeRequestInput(@NotNull Field field, @NotBlank @Size(max = 200) String value) {
    }

    record DecisionInput(@Size(max = 500) String comment) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ChangeRequestResponse(UUID id, UUID employeeId, String employeeName, Field field, String oldValue,
                                 String newValue, String status, String comment, Instant createdAt, Instant reviewedAt,
                                 Boolean canDecide) {
    }

    private final StatutoryRepository statutory;
    private final ChangeRequestRepository requests;
    private final EmployeeService employeeService;
    private final EmployeeRepository employees;
    private final InboxService inbox;
    private final AuditService audit;
    private final RateLimiter rateLimiter;

    ProfileService(StatutoryRepository statutory, ChangeRequestRepository requests, EmployeeService employeeService,
                   EmployeeRepository employees, InboxService inbox, AuditService audit, RateLimiter rateLimiter) {
        this.statutory = statutory;
        this.requests = requests;
        this.employeeService = employeeService;
        this.employees = employees;
        this.inbox = inbox;
        this.audit = audit;
        this.rateLimiter = rateLimiter;
    }

    // ---------- Statutory ----------

    /** HR, Org Admin and self see everything masked; Finance sees payout fields masked; managers nothing. */
    @Transactional(readOnly = true)
    StatutoryResponse get(UUID employeeId) {
        CurrentUser u = CurrentUser.get();
        boolean full = u.isHr() || u.isSelf(employeeId);
        boolean finance = u.has(Role.FINANCE);
        if (!full && !finance) throw ApiException.notFound("Statutory details");
        employeeService.require(employeeId);
        Statutory s = statutory.findByEmployee(employeeId).orElse(null);
        if (s == null) return new StatutoryResponse(employeeId, null, null, null, null, null, null, null, null, null, null, null, null);
        return new StatutoryResponse(employeeId, full ? s.idType : null, full ? mask(s.nationalId) : null,
                full ? mask(s.kraPin) : null, full ? mask(s.nssfNo) : null, full ? mask(s.shaNo) : null,
                full ? mask(s.nitaNo) : null, s.payoutMethod, s.bankName, s.bankBranch, mask(s.bankAccount),
                mask(s.mpesaNumber), s.updatedAt);
    }

    /** HR and Org Admin write; never their own (D-15). Blank strings clear a value. */
    @Transactional
    StatutoryResponse put(UUID employeeId, StatutoryRequest r) {
        if (CurrentUser.get().isSelf(employeeId)) throw ApiException.selfAction();
        employeeService.require(employeeId);
        Statutory s = statutory.findByEmployee(employeeId).orElseGet(() -> {
            Statutory n = new Statutory();
            n.employeeId = employeeId;
            return n;
        });
        if (r.idType() != null) s.idType = r.idType();
        if (r.nationalId() != null) s.nationalId = validate(Field.NATIONAL_ID, r.nationalId(), s.idType);
        if (r.kraPin() != null) s.kraPin = validate(Field.KRA_PIN, r.kraPin(), s.idType);
        if (r.nssfNo() != null) s.nssfNo = validate(Field.NSSF_NO, r.nssfNo(), s.idType);
        if (r.shaNo() != null) s.shaNo = validate(Field.SHA_NO, r.shaNo(), s.idType);
        if (r.nitaNo() != null) s.nitaNo = validate(Field.NITA_NO, r.nitaNo(), s.idType);
        if (r.payoutMethod() != null) s.payoutMethod = r.payoutMethod();
        if (r.bankName() != null) s.bankName = blankToNull(r.bankName());
        if (r.bankBranch() != null) s.bankBranch = blankToNull(r.bankBranch());
        if (r.bankAccount() != null) s.bankAccount = validate(Field.BANK_ACCOUNT, r.bankAccount(), s.idType);
        if (r.mpesaNumber() != null) s.mpesaNumber = validate(Field.MPESA_NUMBER, r.mpesaNumber(), s.idType);
        s.updatedAt = Instant.now();
        statutory.save(s);
        audit.record("statutory.update", "employee", employeeId, null); // never the values (PR-02)
        return get(employeeId);
    }

    /** PE-23: one field, audited before it's returned, 30 an hour per user. Finance only payout fields. */
    @Transactional
    RevealResponse reveal(UUID employeeId, Field field) {
        CurrentUser u = CurrentUser.get();
        boolean allowed = u.isHr() || u.isSelf(employeeId) || (u.has(Role.FINANCE) && PAYOUT_FIELDS.contains(field));
        if (!allowed) throw ApiException.notFound("Statutory details");
        rateLimiter.check("reveal:" + u.userId(), 30, Duration.ofHours(1));
        employeeService.require(employeeId);
        Statutory s = statutory.findByEmployee(employeeId).orElseThrow(() -> ApiException.notFound("Statutory details"));
        audit.record("statutory.reveal", "employee", employeeId, field.name());
        return new RevealResponse(field, value(s, field));
    }

    // ---------- Change requests ----------

    @Transactional
    ChangeRequestResponse request(ChangeRequestInput in) {
        CurrentUser u = CurrentUser.get();
        Employee e = employeeService.require(u.requireEmployeeId());
        Statutory s = statutory.findByEmployee(e.getId()).orElse(null);
        String value = validate(in.field(), in.value(), s == null ? null : s.idType);
        ChangeRequest c = new ChangeRequest();
        c.employeeId = e.getId();
        c.field = in.field().name();
        c.oldValue = current(e, s, in.field());
        c.newValue = value;
        requests.saveAndFlush(c); // PE-17: a second pending request for the field hits uk_pcr_pending -> 409
        inbox.task(NewTask.forRole("HR", TaskType.PROFILE, "Profile change from " + e.displayName() + ": " + label(in.field()),
                "/inbox", "profile_change", c.getId(), e.getId()));
        audit.record("profile_change.request", "employee", e.getId(), in.field().name());
        return response(c, e, u);
    }

    @Transactional(readOnly = true)
    List<ChangeRequestResponse> mine() {
        CurrentUser u = CurrentUser.get();
        Employee e = employeeService.require(u.requireEmployeeId());
        return requests.findByEmployeeIdOrderByCreatedAtDesc(e.getId()).stream().map(c -> response(c, e, u)).toList();
    }

    @Transactional(readOnly = true)
    List<ChangeRequestResponse> list(String status) {
        CurrentUser u = CurrentUser.get();
        List<ChangeRequest> list = requests.findByStatusOrderByCreatedAt(status == null ? "PENDING" : status);
        Map<UUID, Employee> people = employees.findByIdIn(list.stream().map(c -> c.employeeId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(Employee::getId, Function.identity()));
        return list.stream().filter(c -> people.containsKey(c.employeeId)).map(c -> response(c, people.get(c.employeeId), u)).toList();
    }

    /** Applies the new value and keeps the old one on the request. Never your own (D-15). */
    @Transactional
    ChangeRequestResponse decide(UUID id, boolean approve, String comment) {
        CurrentUser u = CurrentUser.get();
        ChangeRequest c = requests.findInOrg(id).orElseThrow(() -> ApiException.notFound("Change request"));
        if (u.isSelf(c.employeeId)) throw ApiException.selfAction();
        if (!"PENDING".equals(c.status)) throw ApiException.conflict("ALREADY_DECIDED", "This request has already been decided");
        Employee e = employeeService.require(c.employeeId);
        if (approve) apply(e, Field.valueOf(c.field), c.newValue);
        c.status = approve ? "APPROVED" : "REJECTED";
        c.comment = comment;
        c.reviewedBy = u.userId();
        c.reviewedAt = Instant.now();
        inbox.completeTasks("profile_change", c.getId());
        inbox.notify(e.getId(), com.ndai.staff.inbox.Event.PROFILE_CHANGE,
                "Your profile change was " + (approve ? "approved" : "not approved"), comment, "/me/profile");
        audit.record(approve ? "profile_change.approve" : "profile_change.reject", "employee", e.getId(), c.field);
        return response(c, e, u);
    }

    // ---------- Internals ----------

    private void apply(Employee e, Field field, String value) {
        if (field.ordinal() <= Field.DATE_OF_BIRTH.ordinal()) {
            switch (field) {
                case FIRST_NAME -> e.setFirstName(value);
                case MIDDLE_NAME -> e.setMiddleName(value);
                case LAST_NAME -> e.setLastName(value);
                case DATE_OF_BIRTH -> e.setDateOfBirth(LocalDate.parse(value));
                default -> {
                }
            }
            return;
        }
        Statutory s = statutory.findByEmployee(e.getId()).orElseGet(() -> {
            Statutory n = new Statutory();
            n.employeeId = e.getId();
            return n;
        });
        switch (field) {
            case ID_TYPE -> s.idType = value;
            case NATIONAL_ID -> s.nationalId = value;
            case KRA_PIN -> s.kraPin = value;
            case NSSF_NO -> s.nssfNo = value;
            case SHA_NO -> s.shaNo = value;
            case NITA_NO -> s.nitaNo = value;
            case PAYOUT_METHOD -> s.payoutMethod = value;
            case BANK_NAME -> s.bankName = value;
            case BANK_BRANCH -> s.bankBranch = value;
            case BANK_ACCOUNT -> s.bankAccount = value;
            case MPESA_NUMBER -> s.mpesaNumber = value;
            default -> {
            }
        }
        s.updatedAt = Instant.now();
        statutory.save(s);
    }

    private static String current(Employee e, Statutory s, Field f) {
        return switch (f) {
            case FIRST_NAME -> e.getFirstName();
            case MIDDLE_NAME -> e.getMiddleName();
            case LAST_NAME -> e.getLastName();
            case DATE_OF_BIRTH -> e.getDateOfBirth() == null ? null : e.getDateOfBirth().toString();
            default -> s == null ? null : value(s, f);
        };
    }

    private static String value(Statutory s, Field f) {
        return switch (f) {
            case ID_TYPE -> s.idType;
            case NATIONAL_ID -> s.nationalId;
            case KRA_PIN -> s.kraPin;
            case NSSF_NO -> s.nssfNo;
            case SHA_NO -> s.shaNo;
            case NITA_NO -> s.nitaNo;
            case PAYOUT_METHOD -> s.payoutMethod;
            case BANK_NAME -> s.bankName;
            case BANK_BRANCH -> s.bankBranch;
            case BANK_ACCOUNT -> s.bankAccount;
            case MPESA_NUMBER -> s.mpesaNumber;
            default -> null;
        };
    }

    /** PE-19 formats. Blank clears (returns null) for statutory fields. */
    static String validate(Field f, String raw, String idType) {
        String v = raw == null ? null : raw.trim().toUpperCase();
        if (v == null || v.isEmpty()) {
            if (f.ordinal() <= Field.DATE_OF_BIRTH.ordinal() && f != Field.MIDDLE_NAME) throw ApiException.badRequest(label(f) + " can't be empty");
            return null;
        }
        switch (f) {
            case FIRST_NAME, MIDDLE_NAME, LAST_NAME -> {
                return raw.trim();
            }
            case DATE_OF_BIRTH -> {
                try {
                    LocalDate d = LocalDate.parse(raw.trim());
                    if (!d.isBefore(LocalDate.now())) throw ApiException.badRequest("Date of birth must be in the past");
                    return d.toString();
                } catch (DateTimeParseException e) {
                    throw ApiException.badRequest("Date of birth must be YYYY-MM-DD");
                }
            }
            case ID_TYPE -> {
                if (!Set.of("NATIONAL_ID", "PASSPORT", "ALIEN_ID").contains(v)) throw ApiException.badRequest("Unknown ID type");
                return v;
            }
            case NATIONAL_ID -> {
                if ((idType == null || "NATIONAL_ID".equals(idType)) && !NATIONAL_ID.matcher(v).matches()) {
                    throw ApiException.badRequest("A national ID number is 7 to 9 digits");
                }
                return v;
            }
            case KRA_PIN -> {
                if (!KRA_PIN.matcher(v).matches()) throw ApiException.badRequest("A KRA PIN looks like A123456789B");
                return v;
            }
            case MPESA_NUMBER -> {
                return PhoneNumbers.require(raw);
            }
            case PAYOUT_METHOD -> {
                if (!v.equals("BANK") && !v.equals("MPESA")) throw ApiException.badRequest("Payout method is BANK or MPESA");
                return v;
            }
            case BANK_NAME, BANK_BRANCH -> {
                return raw.trim();
            }
            default -> {
                if (!v.matches("^[A-Z0-9-]{3,30}$")) throw ApiException.badRequest(label(f) + " has an invalid format");
                return v;
            }
        }
    }

    private ChangeRequestResponse response(ChangeRequest c, Employee e, CurrentUser u) {
        Field f = Field.valueOf(c.field);
        return new ChangeRequestResponse(c.getId(), c.employeeId, e.displayName(), f,
                f.secret ? mask(c.oldValue) : c.oldValue, f.secret ? mask(c.newValue) : c.newValue, c.status, c.comment,
                c.createdAt, c.reviewedAt, u.isHr() && !u.isSelf(c.employeeId) && "PENDING".equals(c.status));
    }

    private static String mask(String v) {
        return FieldCrypto.mask(v);
    }

    private static String label(Field f) {
        String s = f.name().replace('_', ' ').toLowerCase();
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
