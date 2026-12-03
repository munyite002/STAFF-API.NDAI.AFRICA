package com.ndai.staff.employee;

import com.ndai.staff.audit.AuditService;
import com.ndai.staff.auth.MembershipRepository;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.PhoneNumbers;
import com.ndai.staff.contract.ContractRepository;
import com.ndai.staff.inbox.Event;
import com.ndai.staff.inbox.InboxService;
import com.ndai.staff.lifecycle.AssetRepository;
import org.springframework.context.ApplicationEventPublisher;
import java.time.temporal.ChronoUnit;
import com.ndai.staff.employee.EmployeeChildren.EmergencyContact;
import com.ndai.staff.employee.EmployeeChildren.EmergencyContactRepository;
import com.ndai.staff.employee.EmployeeChildren.NextOfKin;
import com.ndai.staff.employee.EmployeeChildren.NextOfKinRepository;
import com.ndai.staff.employee.EmployeeChildren.StatusChange;
import com.ndai.staff.employee.EmployeeChildren.StatusChangeRepository;
import com.ndai.staff.employee.EmployeeDtos.CreateEmployeeRequest;
import com.ndai.staff.employee.EmployeeDtos.DirectoryCard;
import com.ndai.staff.employee.EmployeeDtos.EmergencyContactRequest;
import com.ndai.staff.employee.EmployeeDtos.EmergencyContactResponse;
import com.ndai.staff.employee.EmployeeDtos.EmployeeResponse;
import com.ndai.staff.employee.EmployeeDtos.MyProfileRequest;
import com.ndai.staff.employee.EmployeeDtos.NextOfKinItem;
import com.ndai.staff.employee.EmployeeDtos.OrgChartNode;
import com.ndai.staff.employee.EmployeeDtos.StatusChangeRequest;
import com.ndai.staff.employee.EmployeeDtos.StatusChangeResponse;
import com.ndai.staff.employee.EmployeeDtos.UpdateEmployeeRequest;
import com.ndai.staff.org.OrgRepositories.DepartmentRepository;
import com.ndai.staff.org.OrgRepositories.LocationRepository;
import com.ndai.staff.org.OrgRepositories.PositionRepository;
import com.ndai.staff.org.Organization;
import com.ndai.staff.org.OrganizationRepository;
import com.ndai.staff.security.CurrentUser;
import com.ndai.staff.security.Role;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class EmployeeService {

    private final EmployeeRepository employees;
    private final OrganizationRepository orgs;
    private final DepartmentRepository departments;
    private final PositionRepository positions;
    private final LocationRepository locations;
    private final EmergencyContactRepository contacts;
    private final NextOfKinRepository kin;
    private final StatusChangeRepository statusChanges;
    private final MembershipRepository memberships;
    private final AuditService audit;
    private final ContractRepository contracts;
    private final AssetRepository assets;
    private final InboxService inbox;
    private final ApplicationEventPublisher events;
    private final com.ndai.staff.profile.ProfileRecords.StatutoryRepository statutory;
    private final com.ndai.staff.files.FileService files;

    EmployeeService(EmployeeRepository employees, OrganizationRepository orgs, DepartmentRepository departments,
                    PositionRepository positions, LocationRepository locations, EmergencyContactRepository contacts,
                    NextOfKinRepository kin, StatusChangeRepository statusChanges, MembershipRepository memberships,
                    AuditService audit, ContractRepository contracts, AssetRepository assets, InboxService inbox,
                    ApplicationEventPublisher events,
                    com.ndai.staff.profile.ProfileRecords.StatutoryRepository statutory,
                    com.ndai.staff.files.FileService files) {
        this.statutory = statutory;
        this.files = files;
        this.contracts = contracts;
        this.assets = assets;
        this.inbox = inbox;
        this.events = events;
        this.employees = employees;
        this.orgs = orgs;
        this.departments = departments;
        this.positions = positions;
        this.locations = locations;
        this.contacts = contacts;
        this.kin = kin;
        this.statusChanges = statusChanges;
        this.memberships = memberships;
        this.audit = audit;
    }

    // ---------- Scope helpers, shared with leave and attendance ----------

    public Employee require(UUID id) {
        return employees.findInOrg(id).orElseThrow(() -> ApiException.notFound("Employee"));
    }

    /** True when the caller manages this employee directly. */
    public static boolean isDirectReport(Employee e, CurrentUser u) {
        return u.employeeId() != null && u.employeeId().equals(e.getManagerId());
    }

    /**
     * Loads an employee the caller may see: HR/Admin anyone, a manager their direct reports, everyone themselves,
     * Finance anyone when {@code financeAllowed}. Anything else is 404, so ids can't be probed.
     */
    public Employee requireInScope(UUID id, boolean financeAllowed) {
        CurrentUser u = CurrentUser.get();
        Employee e = require(id);
        boolean ok = u.isHr() || u.isSelf(id) || isDirectReport(e, u) || (financeAllowed && u.has(Role.FINANCE));
        if (!ok) throw ApiException.notFound("Employee");
        return e;
    }

    /** Employees the caller may see in lists: everyone for HR/Admin (and Finance if allowed), else self + reports. */
    public List<Employee> visibleEmployees(boolean financeAllowed) {
        CurrentUser u = CurrentUser.get();
        if (u.isHr() || (financeAllowed && u.has(Role.FINANCE))) {
            return employees.findByStatusNotOrderByFirstName(EmployeeStatus.EXITED);
        }
        List<Employee> list = new java.util.ArrayList<>();
        if (u.employeeId() != null) {
            employees.findInOrg(u.employeeId()).ifPresent(list::add);
            list.addAll(employees.findByManagerId(u.employeeId()));
        }
        return list;
    }

    // ---------- Employees ----------

    @Transactional(readOnly = true)
    Page<EmployeeResponse> list(String q, UUID departmentId, EmployeeStatus status, UUID managerId, Pageable pageable) {
        CurrentUser u = CurrentUser.get();
        Specification<Employee> spec = (root, query, cb) -> cb.conjunction();
        if (!u.isHr()) {
            UUID me = u.employeeId();
            spec = spec.and((root, query, cb) -> me == null ? cb.disjunction()
                    : cb.or(cb.equal(root.get("id"), me), cb.equal(root.get("managerId"), me)));
        }
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim().toLowerCase() + "%";
            spec = spec.and((root, query, cb) -> cb.or(
                    cb.like(cb.lower(root.get("firstName")), like),
                    cb.like(cb.lower(root.get("lastName")), like),
                    cb.like(cb.lower(root.get("preferredName")), like),
                    cb.like(cb.lower(root.get("workEmail")), like),
                    cb.like(cb.lower(root.get("employeeNumber")), like)));
        }
        if (departmentId != null) spec = spec.and((root, query, cb) -> cb.equal(root.get("departmentId"), departmentId));
        if (status != null) spec = spec.and((root, query, cb) -> cb.equal(root.get("status"), status));
        if (managerId != null) spec = spec.and((root, query, cb) -> cb.equal(root.get("managerId"), managerId));
        return employees.findAll(spec, pageable).map(e -> EmployeeResponse.of(e, u.isHr() || u.isSelf(e.getId())));
    }

    @Transactional(readOnly = true)
    EmployeeResponse get(UUID id) {
        CurrentUser u = CurrentUser.get();
        return EmployeeResponse.of(requireInScope(id, false), u.isHr() || u.isSelf(id));
    }

    @Transactional
    EmployeeResponse create(CreateEmployeeRequest r) {
        CurrentUser u = CurrentUser.get();
        EmployeeStatus status = r.status() == null ? EmployeeStatus.ONBOARDING : r.status();
        if (status != EmployeeStatus.ONBOARDING && status != EmployeeStatus.PROBATION && status != EmployeeStatus.ACTIVE) {
            throw ApiException.badRequest("A new employee starts as ONBOARDING, PROBATION or ACTIVE");
        }
        Organization org = orgs.findLocked(u.orgId()).orElseThrow(); // PE-01: number counter under a row lock
        Employee e = new Employee(org.nextEmployeeNumber(), r.firstName().trim(), r.lastName().trim(), r.workEmail(),
                r.startDate(), status);
        e.setMiddleName(r.middleName());
        e.setPreferredName(r.preferredName());
        e.setPersonalEmail(r.personalEmail());
        e.setPhone(PhoneNumbers.optional(r.phone()));
        e.setGender(r.gender());
        e.setDateOfBirth(r.dateOfBirth());
        e.setNationality(r.nationality());
        setRefs(e, r.departmentId(), r.positionId(), r.locationId());
        if (r.managerId() != null) setManager(e, r.managerId());
        if (r.showBirthday() != null) e.setShowBirthday(r.showBirthday());
        e.setBio(r.bio());
        e.setAddress(r.address());
        e.setCounty(r.county());
        e.setSkills(r.skills());
        e.setLinkedin(r.linkedin());
        e.setTshirtSize(r.tshirtSize());
        e.setDietaryNotes(r.dietaryNotes());
        // A duplicate work email hits uk_employees_work_email -> 409 DUPLICATE.
        employees.saveAndFlush(e);
        audit.record("employee.create", "employee", e.getId(), e.getEmployeeNumber());
        events.publishEvent(new EmployeeEvents.Created(e.getId())); // onboarding checklist, pending policies
        return EmployeeResponse.of(e, true);
    }

    /** For the careers module: a hired candidate becomes an employee (onboarding starts as for any new hire). */
    @Transactional
    public UUID createForHire(String firstName, String lastName, String workEmail, String personalEmail, String phone,
                              LocalDate startDate, UUID departmentId, UUID positionId, UUID managerId, UUID locationId) {
        return create(new CreateEmployeeRequest(firstName, null, lastName, null, workEmail, personalEmail, phone, null, null, null,
                departmentId, positionId, managerId, locationId, startDate, null, null, null, null, null, null, null, null, null)).id();
    }

    @Transactional
    EmployeeResponse update(UUID id, UpdateEmployeeRequest r) {
        Employee e = require(id);
        if (r.version() != null && r.version() != e.getVersion()) {
            throw ApiException.conflict("STALE_VERSION", "Someone else changed this record. Reload and try again.");
        }
        if (r.firstName() != null) e.setFirstName(r.firstName().trim());
        if (r.middleName() != null) e.setMiddleName(blankToNull(r.middleName()));
        if (r.lastName() != null) e.setLastName(r.lastName().trim());
        if (r.preferredName() != null) e.setPreferredName(blankToNull(r.preferredName()));
        if (r.workEmail() != null) e.setWorkEmail(r.workEmail());
        if (r.personalEmail() != null) e.setPersonalEmail(blankToNull(r.personalEmail()));
        if (r.phone() != null) e.setPhone(PhoneNumbers.optional(r.phone()));
        if (r.gender() != null) e.setGender(blankToNull(r.gender()));
        if (r.dateOfBirth() != null) e.setDateOfBirth(r.dateOfBirth());
        if (r.nationality() != null) e.setNationality(blankToNull(r.nationality()));
        setRefs(e, r.departmentId() != null ? r.departmentId() : e.getDepartmentId(),
                r.positionId() != null ? r.positionId() : e.getPositionId(),
                r.locationId() != null ? r.locationId() : e.getLocationId());
        if (r.managerId() != null) setManager(e, r.managerId());
        LocalDate oldStart = e.getStartDate();
        UUID oldDepartment = e.getDepartmentId();
        if (r.startDate() != null) e.setStartDate(r.startDate());
        if (r.showBirthday() != null) e.setShowBirthday(r.showBirthday());
        if (r.bio() != null) e.setBio(blankToNull(r.bio()));
        if (r.address() != null) e.setAddress(blankToNull(r.address()));
        if (r.county() != null) e.setCounty(blankToNull(r.county()));
        if (r.skills() != null) e.setSkills(blankToNull(r.skills()));
        if (r.linkedin() != null) e.setLinkedin(blankToNull(r.linkedin()));
        if (r.tshirtSize() != null) e.setTshirtSize(blankToNull(r.tshirtSize()));
        if (r.dietaryNotes() != null) e.setDietaryNotes(blankToNull(r.dietaryNotes()));
        employees.flush();
        audit.record("employee.update", "employee", id, null);
        if (!oldStart.equals(e.getStartDate())) {
            events.publishEvent(new EmployeeEvents.StartDateMoved(id, ChronoUnit.DAYS.between(oldStart, e.getStartDate()))); // LC-03
        }
        if (!java.util.Objects.equals(oldDepartment, e.getDepartmentId())) {
            events.publishEvent(new EmployeeEvents.DepartmentChanged(id)); // PO-04: new audience, new policies
        }
        return EmployeeResponse.of(e, true);
    }

    @Transactional
    void delete(UUID id) {
        Employee e = require(id);
        if (e.getStatus() != EmployeeStatus.ONBOARDING) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only people still onboarding can be deleted. Exit them instead.");
        }
        e.softDelete();
        audit.record("employee.delete", "employee", id, e.getEmployeeNumber());
    }

    @Transactional
    EmployeeResponse updateMyProfile(MyProfileRequest r) {
        Employee e = require(CurrentUser.get().requireEmployeeId());
        if (r.preferredName() != null) e.setPreferredName(blankToNull(r.preferredName()));
        if (r.personalEmail() != null) e.setPersonalEmail(blankToNull(r.personalEmail()));
        if (r.phone() != null) e.setPhone(PhoneNumbers.optional(r.phone()));
        if (r.showBirthday() != null) e.setShowBirthday(r.showBirthday());
        if (r.bio() != null) e.setBio(blankToNull(r.bio()));
        if (r.address() != null) e.setAddress(blankToNull(r.address()));
        if (r.county() != null) e.setCounty(blankToNull(r.county()));
        if (r.skills() != null) e.setSkills(blankToNull(r.skills()));
        if (r.linkedin() != null) e.setLinkedin(blankToNull(r.linkedin()));
        if (r.tshirtSize() != null) e.setTshirtSize(blankToNull(r.tshirtSize()));
        if (r.dietaryNotes() != null) e.setDietaryNotes(blankToNull(r.dietaryNotes()));
        audit.record("employee.self_update", "employee", e.getId(), null);
        return EmployeeResponse.of(e, true);
    }

    // ---------- Status ----------

    @Transactional
    EmployeeResponse changeStatus(UUID id, StatusChangeRequest r) {
        return EmployeeResponse.of(transition(id, r.status(), r.effectiveDate(), r.lastWorkingDay(), r.reason()), true);
    }

    /**
     * PE-04/PE-05: the only way status changes. Writes history, audit and notifications, and publishes StatusChanged.
     * Used by contracts (probation confirmation, exit) too.
     */
    @Transactional
    public Employee transition(UUID id, EmployeeStatus to, LocalDate effectiveDate, LocalDate lastWorkingDay, String reason) {
        CurrentUser u = CurrentUser.get();
        if (u.isSelf(id)) throw ApiException.selfAction(); // D-15
        Employee e = require(id);
        EmployeeStatus from = e.getStatus();
        Organization org = orgs.require(u.orgId());
        LocalDate today = org.today();
        // PE-04: ACTIVE to EXITED only for a fixed-term (or intern/consultant) contract past its end date.
        var current = contracts.findCurrent(id);
        boolean termEnded = from == EmployeeStatus.ACTIVE && to == EmployeeStatus.EXITED
                && current.filter(c -> c.getType().needsEndDate() && c.getEndDate() != null && !c.getEndDate().isAfter(today)).isPresent();
        if (!from.canMoveTo(to) && !termEnded) {
            throw ApiException.conflict("INVALID_TRANSITION", "Can't move from " + from + " to " + to);
        }
        LocalDate effective = effectiveDate != null ? effectiveDate : today;
        if (to == EmployeeStatus.ON_NOTICE || to == EmployeeStatus.EXITED) {
            LocalDate lwd = lastWorkingDay != null ? lastWorkingDay : e.getLastWorkingDay();
            if (lwd == null && termEnded) lwd = current.get().getEndDate();
            if (lwd == null) throw ApiException.badRequest("lastWorkingDay is required");
            e.setLastWorkingDay(lwd);
        }
        if (to == EmployeeStatus.EXITED) {
            // PE-09: nobody leaves with company property.
            if (assets.existsByAssignedTo(id)) {
                throw ApiException.conflict("ASSETS_OUTSTANDING", "Return or write off this person's assets first");
            }
            // PE-11: someone has to take over their reports first.
            if (employees.existsByManagerIdAndStatusNot(id, EmployeeStatus.EXITED)) {
                throw ApiException.conflict("HAS_REPORTS", "Give this person's reports a new manager first");
            }
            memberships.findByOrgIdAndEmployeeId(u.orgId(), id).ifPresent(m -> m.setActive(false));
        }
        // SPEC-ASSUMPTION: applied now even when effectiveDate is in the future (PE-05 wants a job for that).
        e.setStatus(to);
        StatusChange change = new StatusChange();
        change.employeeId = id;
        change.fromStatus = from;
        change.toStatus = to;
        change.effectiveDate = effective;
        change.reason = reason == null ? null : reason.trim();
        change.actorId = u.userId();
        statusChanges.save(change);
        audit.record("employee.status", "employee", id, from + " -> " + to);
        List<UUID> told = new java.util.ArrayList<>(List.of(id));
        if (e.getManagerId() != null) told.add(e.getManagerId());
        inbox.notify(told, Event.STATUS_CHANGE, "Employment status updated for " + e.displayName(), null, "/people/" + id);
        events.publishEvent(new EmployeeEvents.StatusChanged(id, from, to));
        return e;
    }

    @Transactional(readOnly = true)
    List<StatusChangeResponse> statusHistory(UUID id) {
        require(id);
        return statusChanges.findByEmployeeIdOrderByCreatedAtDesc(id).stream().map(StatusChangeResponse::of).toList();
    }

    // ---------- Directory ----------

    @Transactional(readOnly = true)
    List<DirectoryCard> directory(String q, UUID departmentId) {
        String needle = q == null ? null : q.trim().toLowerCase();
        return employees.findByStatusNotOrderByFirstName(EmployeeStatus.EXITED).stream()
                .filter(e -> e.getStatus() != EmployeeStatus.ONBOARDING)
                .filter(e -> departmentId == null || departmentId.equals(e.getDepartmentId()))
                .filter(e -> needle == null || needle.isEmpty() || e.fullName().toLowerCase().contains(needle)
                        || (e.getPreferredName() != null && e.getPreferredName().toLowerCase().contains(needle)))
                .map(DirectoryCard::of).toList();
    }

    @Transactional(readOnly = true)
    List<OrgChartNode> orgChart() {
        return employees.findByStatusNotOrderByFirstName(EmployeeStatus.EXITED).stream().map(OrgChartNode::of).toList();
    }

    // ---------- Emergency contacts: HR, self; managers read their reports' ----------

    @Transactional(readOnly = true)
    List<EmergencyContactResponse> contacts(UUID employeeId) {
        requireInScope(employeeId, false);
        return contacts.findByEmployeeIdOrderByCreatedAt(employeeId).stream().map(EmergencyContactResponse::of).toList();
    }

    @Transactional
    EmergencyContactResponse addContact(UUID employeeId, EmergencyContactRequest r) {
        requireSelfOrHr(employeeId);
        EmergencyContact c = new EmergencyContact();
        c.employeeId = employeeId;
        applyContact(c, r);
        return EmergencyContactResponse.of(contacts.save(c));
    }

    @Transactional
    EmergencyContactResponse updateContact(UUID employeeId, UUID contactId, EmergencyContactRequest r) {
        requireSelfOrHr(employeeId);
        EmergencyContact c = contacts.findById(contactId).filter(x -> x.employeeId.equals(employeeId))
                .orElseThrow(() -> ApiException.notFound("Emergency contact"));
        applyContact(c, r);
        return EmergencyContactResponse.of(c);
    }

    @Transactional
    void deleteContact(UUID employeeId, UUID contactId) {
        requireSelfOrHr(employeeId);
        EmergencyContact c = contacts.findById(contactId).filter(x -> x.employeeId.equals(employeeId))
                .orElseThrow(() -> ApiException.notFound("Emergency contact"));
        contacts.delete(c);
    }

    private void applyContact(EmergencyContact c, EmergencyContactRequest r) {
        c.name = r.name().trim();
        c.relationship = r.relationship().trim();
        c.phone = PhoneNumbers.require(r.phone());
        c.altPhone = PhoneNumbers.optional(r.altPhone());
        c.primary = r.primary();
    }

    // ---------- Next of kin: HR and self only ----------

    @Transactional(readOnly = true)
    List<NextOfKinItem> nextOfKin(UUID employeeId) {
        requireSelfOrHr(employeeId);
        return kin.findByEmployeeIdOrderByCreatedAt(employeeId).stream().map(NextOfKinItem::of).toList();
    }

    /** PE-18: replaces the whole list; shares must total 100 when there are any. */
    @Transactional
    List<NextOfKinItem> replaceNextOfKin(UUID employeeId, List<NextOfKinItem> items) {
        requireSelfOrHr(employeeId);
        BigDecimal total = items.stream().map(NextOfKinItem::sharePct).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (!items.isEmpty() && total.compareTo(BigDecimal.valueOf(100)) != 0) {
            throw ApiException.unprocessable("KIN_SHARE_INVALID", "Shares must add up to 100 (they add up to " + total + ")");
        }
        kin.deleteByEmployeeId(employeeId);
        kin.flush();
        for (NextOfKinItem i : items) {
            NextOfKin k = new NextOfKin();
            k.employeeId = employeeId;
            k.name = i.name().trim();
            k.relationship = i.relationship().trim();
            k.phone = PhoneNumbers.optional(i.phone());
            k.sharePct = i.sharePct();
            kin.save(k);
        }
        audit.record("employee.next_of_kin", "employee", employeeId, items.size() + " entries");
        return items;
    }

    // ---------- Summary and photo ----------

    /** Header, snapshot, completeness (PE-20) and the tabs the caller may open. */
    @Transactional(readOnly = true)
    EmployeeDtos.Summary summary(UUID id) {
        CurrentUser u = CurrentUser.get();
        Employee e = requireInScope(id, false);
        boolean self = u.isSelf(id);
        boolean manager = isDirectReport(e, u);
        var stat = statutory.findByEmployee(id).orElse(null);
        List<EmployeeDtos.CompletenessItem> items = List.of(
                new EmployeeDtos.CompletenessItem("phone", e.getPhone() != null),
                new EmployeeDtos.CompletenessItem("personalEmail", e.getPersonalEmail() != null),
                new EmployeeDtos.CompletenessItem("dateOfBirth", e.getDateOfBirth() != null),
                new EmployeeDtos.CompletenessItem("photo", e.getPhotoFileId() != null),
                new EmployeeDtos.CompletenessItem("emergencyContact", !contacts.findByEmployeeIdOrderByCreatedAt(id).isEmpty()),
                new EmployeeDtos.CompletenessItem("nextOfKin", !kin.findByEmployeeIdOrderByCreatedAt(id).isEmpty()),
                new EmployeeDtos.CompletenessItem("statutoryIds", stat != null && stat.hasIds()),
                new EmployeeDtos.CompletenessItem("payoutDetails", stat != null && stat.hasPayout()));
        int pct = (int) Math.round(items.stream().filter(EmployeeDtos.CompletenessItem::done).count() * 100.0 / items.size());
        List<String> tabs = new java.util.ArrayList<>(List.of("overview"));
        if (u.isHr() || self || manager) tabs.addAll(List.of("leave", "attendance", "documents", "emergencyContacts", "reviews"));
        if (u.isHr() || self) tabs.addAll(List.of("statutory", "nextOfKin", "contracts"));
        if (u.isHr()) tabs.addAll(List.of("warnings", "history"));
        String department = e.getDepartmentId() == null ? null : departments.findById(e.getDepartmentId()).map(d -> d.getName()).orElse(null);
        String position = e.getPositionId() == null ? null : positions.findById(e.getPositionId()).map(p -> p.getTitle()).orElse(null);
        String managerName = e.getManagerId() == null ? null : employees.findInOrg(e.getManagerId()).map(Employee::displayName).orElse(null);
        return new EmployeeDtos.Summary(EmployeeResponse.of(e, u.isHr() || self), department, position, managerName,
                new EmployeeDtos.Completeness(pct, items), tabs);
    }

    @Transactional
    EmployeeResponse uploadMyPhoto(byte[] bytes, String filename) {
        Employee e = require(CurrentUser.get().requireEmployeeId());
        e.setPhotoFileId(files.storePhoto(bytes, filename).getId());
        return EmployeeResponse.of(e, true);
    }

    @Transactional(readOnly = true)
    org.springframework.http.ResponseEntity<byte[]> photo(UUID id) {
        Employee e = require(id);
        if (e.getPhotoFileId() == null) throw ApiException.notFound("Photo");
        var f = files.require(e.getPhotoFileId());
        return org.springframework.http.ResponseEntity.ok()
                .contentType(org.springframework.http.MediaType.parseMediaType(f.getMime()))
                .header("X-Content-Type-Options", "nosniff")
                .body(files.read(f));
    }

    // ---------- Internals ----------

    private void requireSelfOrHr(UUID employeeId) {
        CurrentUser u = CurrentUser.get();
        if (!u.isHr() && !u.isSelf(employeeId)) throw ApiException.notFound("Employee");
        require(employeeId);
    }

    private void setRefs(Employee e, UUID departmentId, UUID positionId, UUID locationId) {
        if (departmentId != null && !departments.existsById(departmentId)) throw ApiException.notFound("Department");
        if (positionId != null && !positions.existsById(positionId)) throw ApiException.notFound("Position");
        if (locationId != null && !locations.existsById(locationId)) throw ApiException.notFound("Location");
        e.setDepartmentId(departmentId);
        e.setPositionId(positionId);
        e.setLocationId(locationId);
    }

    /** PE-03: walking up from the new manager must never reach this employee. */
    private void setManager(Employee e, UUID managerId) {
        Set<UUID> seen = new HashSet<>();
        UUID cursor = managerId;
        while (cursor != null) {
            if (cursor.equals(e.getId()) || !seen.add(cursor)) {
                throw ApiException.conflict("REPORTING_CYCLE", "That would make a reporting loop");
            }
            cursor = require(cursor).getManagerId();
        }
        e.setManagerId(managerId);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
