package com.ndai.staff.documents;

import com.ndai.staff.documents.DocumentService.DocumentPatch;
import com.ndai.staff.documents.DocumentService.DocumentResponse;
import com.ndai.staff.documents.DocumentService.MissingRow;
import com.ndai.staff.documents.DocumentService.RequiredSetting;
import com.ndai.staff.documents.DocumentService.UploadRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@Tag(name = "documents")
@RestController
@RequestMapping("/api/v1")
class DocumentController {

    private static final String HR = "hasAnyRole('ORG_ADMIN','HR')";

    private final DocumentService service;

    DocumentController(DocumentService service) {
        this.service = service;
    }

    @Operation(summary = "A person's documents: latest version per category. Confidential ones only for HR and Admin")
    @GetMapping("/employees/{id}/documents")
    List<DocumentResponse> list(@PathVariable UUID id) {
        return service.list(id);
    }

    @Operation(summary = "Attach an uploaded file (POST /files first). A second upload in a category makes a new version")
    @PostMapping("/employees/{id}/documents")
    @ResponseStatus(HttpStatus.CREATED)
    DocumentResponse upload(@PathVariable UUID id, @Valid @RequestBody UploadRequest request) {
        return service.upload(id, request);
    }

    @GetMapping("/documents/{id}/versions")
    List<DocumentResponse> versions(@PathVariable UUID id) {
        return service.versions(id);
    }

    @Operation(summary = "Download the file (attachment). Every download is audited")
    @GetMapping("/documents/{id}/download")
    @Transactional
    ResponseEntity<byte[]> download(@PathVariable UUID id) {
        return service.download(id);
    }

    @PatchMapping("/documents/{id}")
    @PreAuthorize(HR)
    DocumentResponse patch(@PathVariable UUID id, @Valid @RequestBody DocumentPatch request) {
        return service.patch(id, request);
    }

    @DeleteMapping("/documents/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize(HR)
    void delete(@PathVariable UUID id) {
        service.delete(id);
    }

    @Operation(summary = "People missing required documents for their contract type")
    @GetMapping("/documents/missing")
    @PreAuthorize(HR)
    List<MissingRow> missing() {
        return service.missing();
    }

    @Operation(summary = "Documents expiring within N days (and already expired)")
    @GetMapping("/documents/expiring")
    @PreAuthorize(HR)
    List<DocumentResponse> expiring(@RequestParam(defaultValue = "30") int days) {
        return service.expiring(days);
    }

    @GetMapping("/required-documents")
    @PreAuthorize(HR)
    List<RequiredSetting> required() {
        return service.requiredSettings();
    }

    @Operation(summary = "Replace the required-document checklist per contract type")
    @PutMapping("/required-documents")
    @PreAuthorize(HR)
    List<RequiredSetting> setRequired(@Valid @RequestBody List<@Valid RequiredSetting> request) {
        return service.setRequired(request);
    }
}
