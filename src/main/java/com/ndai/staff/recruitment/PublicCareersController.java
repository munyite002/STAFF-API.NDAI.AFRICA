package com.ndai.staff.recruitment;

import com.ndai.staff.recruitment.RecruitmentDtos.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.multipart.MultipartFile;

import java.time.Duration;
import java.util.UUID;

/** No-login careers API for the company website and the apply / status / offer pages (spec 6.2). */
@Tag(name = "careers-public")
@RestController
@RequestMapping("/public/v1")
class PublicCareersController {

    private static final CacheControl ONE_MINUTE = CacheControl.maxAge(Duration.ofSeconds(60)).cachePublic();

    private final PublicCareersService service;

    PublicCareersController(PublicCareersService service) {
        this.service = service;
    }

    @GetMapping("/orgs/{org}")
    ResponseEntity<PublicOrg> org(@PathVariable String org, HttpServletRequest http, WebRequest req) {
        return cached(service.org(org, http.getRemoteAddr()), req);
    }

    @GetMapping("/orgs/{org}/jobs")
    @Operation(summary = "Open public jobs. Versioned contract: the website depends on this shape.")
    ResponseEntity<PublicList> jobs(@PathVariable String org, @RequestParam(required = false) String department,
                                    @RequestParam(required = false) String location, @RequestParam(required = false) String type,
                                    @RequestParam(required = false) String workplace, @RequestParam(required = false) String q,
                                    @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int pageSize,
                                    HttpServletRequest http, WebRequest req) {
        return cached(service.jobs(org, department, location, type, workplace, q, page, pageSize, http.getRemoteAddr()), req);
    }

    @GetMapping("/orgs/{org}/jobs.json")
    ResponseEntity<PublicList> feed(@PathVariable String org, HttpServletRequest http, WebRequest req) {
        return cached(service.feed(org, http.getRemoteAddr()), req);
    }

    @GetMapping(value = "/orgs/{org}/jobs.rss", produces = "application/rss+xml")
    ResponseEntity<String> rss(@PathVariable String org, HttpServletRequest http, WebRequest req) {
        String body = service.rss(org, http.getRemoteAddr());
        String etag = etag(body);
        if (req.checkNotModified(etag)) return null;
        return ResponseEntity.ok().cacheControl(ONE_MINUTE).eTag(etag).contentType(MediaType.parseMediaType("application/rss+xml; charset=utf-8"))
                .body(body);
    }

    @GetMapping("/orgs/{org}/jobs/{job}")
    @Operation(summary = "Job detail with jsonLd. 410 {status, title, otherJobsUrl} once closed or paused; 404 if unknown.")
    ResponseEntity<Object> job(@PathVariable String org, @PathVariable String job, HttpServletRequest http, WebRequest req) {
        ResponseEntity<Object> res = service.job(org, job, http.getRemoteAddr());
        if (!res.getStatusCode().is2xxSuccessful()) return res;
        return cached(res.getBody(), req);
    }

    @GetMapping("/orgs/{org}/jobs/{job}/form")
    PublicForm form(@PathVariable String org, @PathVariable String job, HttpServletRequest http) {
        return service.form(org, job, http.getRemoteAddr());
    }

    @PostMapping(value = "/orgs/{org}/jobs/{job}/uploads", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Upload one file before submit (kind=cv: PDF/DOCX; other: PDF/JPG/PNG; max 5 MB). Valid 2 hours.")
    UploadResponse upload(@PathVariable String org, @PathVariable String job, @RequestParam("file") MultipartFile file,
                          @RequestParam(defaultValue = "cv") String kind, @RequestParam(required = false) String captchaToken,
                          HttpServletRequest http) {
        return service.upload(org, job, file, kind, captchaToken, http.getRemoteAddr());
    }

    @PostMapping("/orgs/{org}/jobs/{job}/applications")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Submit an application. 409 ALREADY_APPLIED for a second application by the same email.")
    SubmitResponse submit(@PathVariable String org, @PathVariable String job, @Valid @RequestBody SubmitRequest r,
                          HttpServletRequest http) {
        return service.submit(org, job, r, http.getRemoteAddr(), http.getHeader(HttpHeaders.USER_AGENT));
    }

    @GetMapping("/applications/status")
    StatusResponse status(@RequestParam String token, HttpServletRequest http) {
        return service.status(token, http.getRemoteAddr());
    }

    @PostMapping("/applications/withdraw")
    StatusResponse withdraw(@Valid @RequestBody TokenRequest r, HttpServletRequest http) {
        return service.withdraw(r.token(), http.getRemoteAddr());
    }

    @PostMapping("/applications/delete-request")
    @Operation(summary = "Ask for data deletion; HR has 30 days to act")
    StatusResponse deleteRequest(@Valid @RequestBody TokenRequest r, HttpServletRequest http) {
        return service.deleteRequest(r.token(), http.getRemoteAddr());
    }

    @PostMapping("/applications/cv")
    @Operation(summary = "Replace the CV while the application is still in its first stage (upload it first)")
    StatusResponse updateCv(@Valid @RequestBody CvUpdateRequest r, HttpServletRequest http) {
        return service.updateCv(r, http.getRemoteAddr());
    }

    @GetMapping("/interviews/{id}.ics")
    ResponseEntity<byte[]> interviewIcs(@PathVariable UUID id, HttpServletRequest http) {
        return service.interviewIcs(id, http.getRemoteAddr());
    }

    @GetMapping("/offers/{token}")
    OfferView offer(@PathVariable String token, HttpServletRequest http) {
        return service.offer(token, http.getRemoteAddr());
    }

    @GetMapping("/offers/{token}/letter")
    ResponseEntity<byte[]> offerLetter(@PathVariable String token, HttpServletRequest http) {
        return service.offerLetter(token, http.getRemoteAddr());
    }

    @PostMapping("/offers/{token}/decision")
    OfferView decide(@PathVariable String token, @Valid @RequestBody DecisionRequest r, HttpServletRequest http) {
        return service.decide(token, r.accept(), http.getRemoteAddr());
    }

    @GetMapping("/domains/{host}")
    @Operation(summary = "Which org a custom apply domain (e.g. jobs.example.com) belongs to")
    DomainResponse domain(@PathVariable String host, HttpServletRequest http) {
        return service.domain(host, http.getRemoteAddr());
    }

    @PostMapping("/talent-pool/renew")
    RenewResponse renew(@Valid @RequestBody TokenRequest r, HttpServletRequest http) {
        return service.renewTalentPool(r.token(), http.getRemoteAddr());
    }

    private static <T> ResponseEntity<T> cached(T body, WebRequest req) {
        String etag = etag(com.ndai.staff.common.Json.write(body));
        if (req.checkNotModified(etag)) return null;
        return ResponseEntity.ok().cacheControl(ONE_MINUTE).eTag(etag).body(body);
    }

    private static String etag(String body) {
        return "\"" + CareersSupport.hash(body).substring(0, 32) + "\"";
    }

}
