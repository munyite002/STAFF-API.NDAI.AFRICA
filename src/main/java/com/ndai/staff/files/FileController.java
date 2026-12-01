package com.ndai.staff.files;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.UUID;

@Tag(name = "files")
@RestController
@RequestMapping("/api/v1/files")
class FileController {

    record FileResponse(UUID fileId, String filename, String mime, long size) {
    }

    private final FileService files;

    FileController(FileService files) {
        this.files = files;
    }

    @Operation(summary = "Upload a file (PDF, JPG, PNG, DOCX, XLSX; max 10 MB). Attach it with a later call using fileId")
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    FileResponse upload(@RequestPart("file") MultipartFile file) throws IOException {
        StoredFile f = files.store(file.getBytes(), file.getOriginalFilename(), FileService.DOCUMENT_TYPES);
        return new FileResponse(f.getId(), f.getFilename(), f.getMime(), f.getSize());
    }
}
