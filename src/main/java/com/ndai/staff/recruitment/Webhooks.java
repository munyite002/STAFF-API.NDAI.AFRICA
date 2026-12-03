package com.ndai.staff.recruitment;

import com.ndai.staff.common.Json;
import com.ndai.staff.inbox.Event;
import com.ndai.staff.inbox.InboxService;
import com.ndai.staff.recruitment.RecruitmentRecords.Job;
import com.ndai.staff.recruitment.RecruitmentRecords.Settings;
import com.ndai.staff.recruitment.RecruitmentRecords.WebhookDelivery;
import com.ndai.staff.recruitment.RecruitmentRecords.WebhookRepo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tells the company website that jobs changed (spec 6.4). Payloads carry only org and job slugs, never candidate data.
 * Signed: X-StaffHub-Signature = sha256=HMAC-SHA256(secret, timestamp + "." + body). Retries at 1, 5, 30 and 120 minutes.
 */
@Component
class Webhooks {

    private static final Logger log = LoggerFactory.getLogger(Webhooks.class);
    static final List<Duration> RETRIES = List.of(Duration.ofMinutes(1), Duration.ofMinutes(5), Duration.ofMinutes(30),
            Duration.ofMinutes(120));

    private final WebhookRepo deliveries;
    private final CareersSupport support;
    private final InboxService inbox;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    Webhooks(WebhookRepo deliveries, CareersSupport support, InboxService inbox) {
        this.deliveries = deliveries;
        this.support = support;
        this.inbox = inbox;
    }

    /** Queues job.published / job.updated / job.paused / job.closed when the org has a webhook URL. */
    void jobEvent(String event, Job j) {
        Settings s = support.settings();
        if (s.webhookUrl == null || s.webhookUrl.isBlank()) return;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event", event);
        payload.put("orgSlug", s.publicSlug);
        payload.put("jobSlug", j.slug);
        payload.put("occurredAt", Instant.now().toString());
        WebhookDelivery d = new WebhookDelivery();
        d.event = event;
        d.payload = Json.write(payload);
        deliveries.save(d);
    }

    /** One attempt; updates the row. Called by the sender job inside the delivery's org. */
    void attempt(WebhookDelivery d, Settings s) {
        d.attempt++;
        try {
            int code = post(s.webhookUrl, s.webhookSecret, d.payload);
            d.statusCode = code;
            if (code >= 200 && code < 300) {
                d.status = "SENT";
                d.deliveredAt = Instant.now();
                return;
            }
            d.lastError = "HTTP " + code;
        } catch (Exception e) {
            d.lastError = truncate(String.valueOf(e.getMessage()));
        }
        if (d.attempt > RETRIES.size()) {
            d.status = "FAILED";
            log.warn("Webhook delivery failed for good id={} event={}", d.getId(), d.event);
            inbox.notify(support.hrPeople(d.getOrgId()), Event.RECRUITMENT, "Website webhook failed: " + d.event,
                    "The website was not told about a job change after 5 tries. Check the webhook URL in Recruitment settings.",
                    "/recruitment/settings");
        } else {
            d.nextRetryAt = Instant.now().plus(RETRIES.get(d.attempt - 1));
        }
    }

    /** POST with signature headers; returns the HTTP status. */
    int post(String url, String secret, String body) throws Exception {
        String ts = String.valueOf(Instant.now().getEpochSecond());
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("X-StaffHub-Timestamp", ts)
                .header("X-StaffHub-Signature", signature(secret == null ? "" : secret, ts, body))
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
        return http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    static String signature(String secret, String timestamp, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return "sha256=" + HexFormat.of().formatHex(mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String truncate(String s) {
        return s.length() > 500 ? s.substring(0, 500) : s;
    }
}
