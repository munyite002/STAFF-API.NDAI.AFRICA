package com.ndai.staff.documents;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ndai.staff.audit.AuditService;
import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.TenantEntity;
import com.ndai.staff.contract.Contract;
import com.ndai.staff.contract.ContractRepository;
import com.ndai.staff.documents.EmployeeDocument.Category;
import com.ndai.staff.employee.Employee;
import com.ndai.staff.employee.EmployeeRepository;
import com.ndai.staff.employee.EmployeeService;
import com.ndai.staff.employee.EmployeeStatus;
import com.ndai.staff.files.FileService;
import com.ndai.staff.files.StoredFile;
import com.ndai.staff.org.OrganizationRepository;
import com.ndai.staff.security.CurrentUser;
import com.ndai.staff.security.Role;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class DocumentService {

    @Entity
    @Table(name = "required_documents")
    static class Required extends TenantEntity {
        @Column(name = "contract_type", nullable = false)
        String contractType;
        @Column(nullable = false)
        String category;
    }

    interface RequiredRepo extends JpaRepository<Required, UUID> {
        List<Required> findAllByOrderByContractType();
    }

    record UploadRequest(@NotNull UUID fileId, @NotNull Category category, @NotBlank @Size(max = 200) String title,
                         LocalDate issueDate, LocalDate expiryDate, boolean confidential, Boolean visibleToEmployee) {
    }

    record DocumentPatch(@Size(min = 1, max = 200) String title, LocalDate issueDate, LocalDate expiryDate,
                         Boolean confidential, Boolean visibleToEmployee) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record DocumentResponse(UUID id, UUID employeeId, Category category, String title, int version, String filename,
                            String mime, long size, LocalDate issueDate, LocalDate expiryDate, Boolean confidential,
                            Boolean visibleToEmployee, Instant createdAt) {
    }

    record MissingRow(UUID employeeId, String employeeName, String contractType, List<Category> missing) {
    }

    record RequiredSetting(@NotBlank String contractType, @NotNull List<Category> categories) {
    }

    private final EmployeeDocument.Repo documents;
    private final RequiredRepo required;
    private final FileService files;
    private final EmployeeService employeeService;
    private final EmployeeRepository employees;
    private final ContractRepository contracts;
    private final OrganizationRepository orgs;
    private final AuditService audit;

    DocumentService(EmployeeDocument.Repo documents, RequiredRepo required, FileService files,
                    EmployeeService employeeService, EmployeeRepository employees, ContractRepository contracts,
                    OrganizationRepository orgs, AuditService audit) {
        this.documents = documents;
        this.required = required;
        this.files = files;
        this.employeeService = employeeService;
        this.employees = employees;
        this.contracts = contracts;
        this.orgs = orgs;
        this.audit = audit;
    }

    // ---------- For other modules ----------

    /** Stores a server-made PDF (letters, reviews) as a new document version (DO-09). */
    public EmployeeDocument attachGenerated(UUID employeeId, Category category, String title, byte[] pdf,
                                            boolean confidential, boolean visibleToEmployee) {
        StoredFile f = files.storeGenerated(pdf, title + ".pdf", FileService.PDF);
        return add(employeeId, category, title, f.getId(), null, null, confidential, visibleToEmployee);
    }

    /** Files another module already stored (a hired candidate's CV), added as an employee document. */
    public EmployeeDocument attachFile(UUID employeeId, Category category, String title, UUID fileId) {
        return add(employeeId, category, title, fileId, null, null, false, true);
    }

    /** Streams a document's file if the caller may see it; audited (DO-03). */
    public ResponseEntity<byte[]> download(UUID documentId) {
        EmployeeDocument d = visible(documentId);
        StoredFile f = files.require(d.fileId);
        audit.record("document.download", "document", d.getId(), d.category.name());
        return files.download(f);
    }

    public boolean hasCategory(UUID employeeId, Category category) {
        return !documents.findByEmployeeIdAndCategoryOrderByVersionDesc(employeeId, category).isEmpty();
    }

    // ---------- Endpoints ----------

    @Transactional(readOnly = true)
    List<DocumentResponse> list(UUID employeeId) {
        Employee e = employeeService.requireInScope(employeeId, false);
        CurrentUser u = CurrentUser.get();
        List<EmployeeDocument> all = documents.findByEmployeeIdOrderByCategoryAscVersionDesc(e.getId());
        // Latest version per single-file category; every file for many-file categories.
        Set<Category> seen = EnumSet.noneOf(Category.class);
        List<EmployeeDocument> shown = new ArrayList<>();
        for (EmployeeDocument d : all) {
            if (!canSee(d, e, u)) continue;
            if (d.category.many || seen.add(d.category)) shown.add(d);
        }
        return responses(shown, u.isHr());
    }

    @Transactional
    DocumentResponse upload(UUID employeeId, UploadRequest r) {
        CurrentUser u = CurrentUser.get();
        Employee e = employeeService.requireInScope(employeeId, false);
        boolean self = u.isSelf(e.getId());
        boolean manager = EmployeeService.isDirectReport(e, u);
        if (!u.isHr()) {
            // DO-07: employees upload to their own record, never confidential; managers for reports, non-confidential.
            if (!(self || manager) || r.confidential()) throw ApiException.forbidden();
        }
        StoredFile f = files.require(r.fileId());
        if (!FileService.DOCUMENT_TYPES.contains(f.getMime())) throw ApiException.badRequest("Unsupported file");
        boolean visible = r.visibleToEmployee() == null || r.visibleToEmployee();
        EmployeeDocument d = add(e.getId(), r.category(), r.title().trim(), f.getId(), r.issueDate(), r.expiryDate(),
                r.confidential(), u.isHr() ? visible : true);
        audit.record("document.upload", "document", d.getId(), d.category + " v" + d.version);
        return responses(List.of(d), u.isHr()).getFirst();
    }

    @Transactional(readOnly = true)
    List<DocumentResponse> versions(UUID documentId) {
        EmployeeDocument d = visible(documentId);
        CurrentUser u = CurrentUser.get();
        Employee e = employeeService.require(d.employeeId);
        return responses(documents.findByEmployeeIdAndCategoryOrderByVersionDesc(d.employeeId, d.category).stream()
                .filter(x -> d.category.many ? x.getId().equals(d.getId()) : canSee(x, e, u)).toList(), u.isHr());
    }

    @Transactional
    DocumentResponse patch(UUID documentId, DocumentPatch p) {
        EmployeeDocument d = TenantEntity.owned(documents.findById(documentId), "Document");
        if (p.title() != null) d.title = p.title().trim();
        if (p.issueDate() != null) d.issueDate = p.issueDate();
        if (p.expiryDate() != null) d.expiryDate = p.expiryDate();
        if (p.confidential() != null) d.confidential = p.confidential();
        if (p.visibleToEmployee() != null) d.visibleToEmployee = p.visibleToEmployee();
        audit.record("document.update", "document", d.getId(), null);
        return responses(List.of(d), true).getFirst();
    }

    @Transactional
    void delete(UUID documentId) {
        EmployeeDocument d = TenantEntity.owned(documents.findById(documentId), "Document");
        d.deletedAt = Instant.now();
        audit.record("document.delete", "document", d.getId(), d.category.name());
    }

    /** DO-08: required categories for each person's current contract type, minus what they have. */
    @Transactional(readOnly = true)
    List<MissingRow> missing() {
        Map<String, List<Category>> byType = required.findAllByOrderByContractType().stream()
                .collect(Collectors.groupingBy(r -> r.contractType, Collectors.mapping(r -> Category.valueOf(r.category), Collectors.toList())));
        Map<UUID, Set<Category>> have = new HashMap<>();
        documents.findAllByOrderByEmployeeId().forEach(d -> have.computeIfAbsent(d.employeeId, k -> EnumSet.noneOf(Category.class)).add(d.category));
        Map<UUID, Contract> current = contracts.findByCurrentTrue().stream()
                .collect(Collectors.toMap(Contract::getEmployeeId, c -> c, (a, b) -> a));
        List<MissingRow> rows = new ArrayList<>();
        for (Employee e : employees.findByStatusNotOrderByFirstName(EmployeeStatus.EXITED)) {
            Contract c = current.get(e.getId());
            if (c == null) continue;
            List<Category> need = byType.getOrDefault(c.getType().name(), List.of()).stream()
                    .filter(cat -> !have.getOrDefault(e.getId(), Set.of()).contains(cat)).toList();
            if (!need.isEmpty()) rows.add(new MissingRow(e.getId(), e.displayName(), c.getType().name(), need));
        }
        return rows;
    }

    @Transactional(readOnly = true)
    List<DocumentResponse> expiring(int days) {
        LocalDate today = orgs.require(CurrentUser.get().orgId()).today();
        return responses(documents.findByExpiryDateBetweenOrderByExpiryDate(today.minusYears(10), today.plusDays(days)), true);
    }

    @Transactional(readOnly = true)
    List<RequiredSetting> requiredSettings() {
        Map<String, List<Category>> byType = new LinkedHashMap<>();
        required.findAllByOrderByContractType().forEach(r ->
                byType.computeIfAbsent(r.contractType, k -> new ArrayList<>()).add(Category.valueOf(r.category)));
        return byType.entrySet().stream().map(e -> new RequiredSetting(e.getKey(), e.getValue())).toList();
    }

    @Transactional
    List<RequiredSetting> setRequired(List<RequiredSetting> settings) {
        required.deleteAll(required.findAll());
        required.flush();
        for (RequiredSetting s : settings) {
            Contract.Type.valueOf(s.contractType()); // validates
            for (Category c : Set.copyOf(s.categories())) {
                Required r = new Required();
                r.contractType = s.contractType();
                r.category = c.name();
                required.save(r);
            }
        }
        audit.record("required_documents.update", "organization", CurrentUser.get().orgId(), null);
        return requiredSettings();
    }

    // ---------- Internals ----------

    private EmployeeDocument add(UUID employeeId, Category category, String title, UUID fileId, LocalDate issue,
                                 LocalDate expiry, boolean confidential, boolean visible) {
        EmployeeDocument d = new EmployeeDocument();
        d.employeeId = employeeId;
        d.category = category;
        d.title = title;
        d.fileId = fileId;
        d.issueDate = issue;
        d.expiryDate = expiry;
        d.confidential = confidential;
        d.visibleToEmployee = visible;
        d.uploadedBy = uploader();
        if (!category.many) {
            d.version = documents.findByEmployeeIdAndCategoryOrderByVersionDesc(employeeId, category).stream()
                    .mapToInt(x -> x.version).max().orElse(0) + 1;
        }
        return documents.save(d);
    }

    /** DO-04: confidential only for HR and Org Admin, invisible to everyone else including its subject. */
    private static boolean canSee(EmployeeDocument d, Employee e, CurrentUser u) {
        if (u.isHr()) return true;
        if (d.confidential) return false;
        if (u.isSelf(e.getId())) return d.visibleToEmployee;
        return EmployeeService.isDirectReport(e, u);
    }

    private EmployeeDocument visible(UUID documentId) {
        CurrentUser u = CurrentUser.get();
        EmployeeDocument d = documents.findInOrg(documentId).orElseThrow(() -> ApiException.notFound("Document"));
        Employee e = employeeService.require(d.employeeId);
        if (!canSee(d, e, u)) throw ApiException.notFound("Document");
        return d;
    }

    private List<DocumentResponse> responses(List<EmployeeDocument> list, boolean hrView) {
        return list.stream().map(d -> {
            StoredFile f = files.require(d.fileId);
            return new DocumentResponse(d.getId(), d.employeeId, d.category, d.title, d.version, f.getFilename(), f.getMime(),
                    f.getSize(), d.issueDate, d.expiryDate, hrView ? d.confidential : null,
                    hrView ? d.visibleToEmployee : null, d.createdAt);
        }).toList();
    }

    private static UUID uploader() {
        try {
            return CurrentUser.get().userId();
        } catch (RuntimeException e) {
            return null;
        }
    }

    static boolean finance(CurrentUser u) {
        return u.has(Role.FINANCE);
    }
}
