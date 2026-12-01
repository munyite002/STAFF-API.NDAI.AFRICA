package com.ndai.staff.attendance;

import com.ndai.staff.attendance.AttendanceCapture.BulkRequest;
import com.ndai.staff.attendance.AttendanceCapture.BulkResult;
import com.ndai.staff.attendance.AttendanceCapture.ConvertInput;
import com.ndai.staff.attendance.AttendanceCapture.CorrectionInput;
import com.ndai.staff.attendance.AttendanceCapture.CorrectionResponse;
import com.ndai.staff.attendance.AttendanceCapture.DeviceInput;
import com.ndai.staff.attendance.AttendanceCapture.DeviceResponse;
import com.ndai.staff.attendance.AttendanceCapture.ExceptionItem;
import com.ndai.staff.attendance.AttendanceCapture.GridRow;
import com.ndai.staff.attendance.AttendanceCapture.ImportPreview;
import com.ndai.staff.attendance.AttendanceCapture.MapEntry;
import com.ndai.staff.attendance.AttendanceCapture.ReasonInput;
import com.ndai.staff.attendance.AttendanceCapture.RemoteInput;
import com.ndai.staff.attendance.AttendanceCapture.RemoteResponse;
import com.ndai.staff.common.Periods;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Tag(name = "attendance")
@RestController
@RequestMapping("/api/v1")
class AttendanceCaptureController {

    private static final String HR = "hasAnyRole('ORG_ADMIN','HR')";

    private final AttendanceCapture capture;

    AttendanceCaptureController(AttendanceCapture capture) {
        this.capture = capture;
    }

    // ---------- Devices ----------
    @GetMapping("/attendance/devices")
    @PreAuthorize(HR)
    List<DeviceResponse> devices() {
        return capture.listDevices();
    }

    @PostMapping("/attendance/devices")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(HR)
    DeviceResponse createDevice(@Valid @RequestBody DeviceInput request) {
        return capture.createDevice(request);
    }

    @Operation(summary = "Map device user ids to employees. Punches held for those users are filed now")
    @PutMapping("/attendance/devices/{id}/user-map")
    @PreAuthorize(HR)
    DeviceResponse mapUsers(@PathVariable UUID id, @Valid @RequestBody List<@Valid MapEntry> request) {
        return capture.mapUsers(id, request);
    }

    @Operation(summary = "Device collectors push punches here with header X-Api-Key (up to 1,000 per call)",
            description = "Each punch: deviceUserId (or employeeNumber), ts (ISO instant), direction IN|OUT. Duplicates are ignored; "
                    + "unknown device users are held until mapped; punches more than 5 minutes ahead are rejected.",
            security = @SecurityRequirement(name = "apiKey"))
    @PostMapping("/attendance/punches/bulk")
    BulkResult bulk(@Valid @RequestBody BulkRequest request) {
        return capture.bulk(request);
    }

    // ---------- CSV import ----------
    @Operation(summary = "Upload a CSV (employee number, date, time in, time out). Returns a preview; commit to save")
    @PostMapping(value = "/attendance/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(HR)
    ImportPreview importCsv(@RequestPart("file") MultipartFile file) throws IOException {
        return capture.importCsv(file.getBytes());
    }

    @PostMapping("/attendance/import/{id}/commit")
    @PreAuthorize(HR)
    ImportPreview commit(@PathVariable UUID id) {
        return capture.commitImport(id);
    }

    // ---------- Corrections ----------
    @Operation(summary = "Correct a day (Admin, HR): a status, or times in/out. In a closed month only Org Admin")
    @PutMapping("/attendance/days/{employeeId}/{date}")
    @PreAuthorize(HR)
    CorrectionResponse correct(@PathVariable UUID employeeId, @PathVariable LocalDate date, @Valid @RequestBody CorrectionInput request) {
        return capture.correct(employeeId, date, request);
    }

    @Operation(summary = "Ask HR to fix a day (myself, or a manager for a report)")
    @PostMapping("/attendance/days/{employeeId}/{date}/propose-correction")
    @ResponseStatus(HttpStatus.CREATED)
    CorrectionResponse propose(@PathVariable UUID employeeId, @PathVariable LocalDate date, @Valid @RequestBody CorrectionInput request) {
        return capture.propose(employeeId, date, request);
    }

    @GetMapping("/attendance/corrections")
    @PreAuthorize(HR)
    List<CorrectionResponse> corrections(@RequestParam(required = false) String state) {
        return capture.listCorrections(state);
    }

    @PostMapping("/attendance/corrections/{id}/approve")
    @PreAuthorize(HR)
    CorrectionResponse approveCorrection(@PathVariable UUID id) {
        return capture.decideCorrection(id, true);
    }

    @PostMapping("/attendance/corrections/{id}/reject")
    @PreAuthorize(HR)
    CorrectionResponse rejectCorrection(@PathVariable UUID id) {
        return capture.decideCorrection(id, false);
    }

    // ---------- Remote work ----------
    @Operation(summary = "Ask to work remotely or on site at a client for a day. Approved remote days count as present")
    @PostMapping("/remote-work")
    @ResponseStatus(HttpStatus.CREATED)
    RemoteResponse remote(@Valid @RequestBody RemoteInput request) {
        return capture.requestRemote(request);
    }

    @GetMapping("/remote-work")
    List<RemoteResponse> remoteList(@RequestParam LocalDate from, @RequestParam LocalDate to) {
        return capture.listRemote(from, to);
    }

    @PostMapping("/remote-work/{id}/approve")
    RemoteResponse approveRemote(@PathVariable UUID id) {
        return capture.decideRemote(id, true);
    }

    @PostMapping("/remote-work/{id}/reject")
    RemoteResponse rejectRemote(@PathVariable UUID id) {
        return capture.decideRemote(id, false);
    }

    // ---------- Absence notices ----------
    @Operation(summary = "Count a late notice as 'with notice' (Admin, HR), with a reason")
    @PostMapping("/absence-notices/{id}/reclassify")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize(HR)
    void reclassify(@PathVariable UUID id, @Valid @RequestBody ReasonInput request) {
        capture.reclassify(id, request.reason());
    }

    @Operation(summary = "Turn a notice into approved leave (Admin, HR), e.g. sick leave. Deducts from the balance")
    @PostMapping("/absence-notices/{id}/convert")
    @PreAuthorize(HR)
    Map<String, UUID> convert(@PathVariable UUID id, @Valid @RequestBody ConvertInput request) {
        return capture.convert(id, request);
    }

    // ---------- Views ----------
    @Operation(summary = "Department month grid: one status per day per person, plus totals")
    @GetMapping("/attendance/grid")
    List<GridRow> grid(@RequestParam String period, @RequestParam(required = false) UUID departmentId) {
        return capture.grid(Periods.parse(period), departmentId);
    }

    @Operation(summary = "Exceptions to look at before closing: missing clock-outs, absences without notice, late streaks, unmapped punches")
    @GetMapping("/attendance/exceptions")
    List<ExceptionItem> exceptions(@RequestParam String period) {
        return capture.exceptions(Periods.parse(period));
    }
}
