package com.ndai.staff.inbox;

import com.ndai.staff.inbox.InboxRecords.OutboxMessage;
import com.ndai.staff.inbox.InboxRecords.OutboxRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;

/**
 * Delivers the outbox every 30 seconds, after the actions that queued it have committed (CO-05).
 * Email goes over SMTP when MAIL_HOST is set; SMS through Africa's Talking when AT_API_KEY is set.
 * Without them, messages are marked SKIPPED and logged (local development).
 */
@Component
class OutboxSender {

    private static final Logger log = LoggerFactory.getLogger(OutboxSender.class);
    private static final int MAX_ATTEMPTS = 6;

    private final OutboxRepository outbox;
    private final ObjectProvider<JavaMailSender> mail;
    private final TransactionTemplate tx;
    private final String mailFrom;
    private final String atUsername;
    private final String atApiKey;
    private final String atSender;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    OutboxSender(OutboxRepository outbox, ObjectProvider<JavaMailSender> mail, TransactionTemplate tx,
                 @Value("${app.mail-from}") String mailFrom,
                 @Value("${app.sms.username:}") String atUsername,
                 @Value("${app.sms.api-key:}") String atApiKey,
                 @Value("${app.sms.sender:}") String atSender) {
        this.outbox = outbox;
        this.mail = mail;
        this.tx = tx;
        this.mailFrom = mailFrom;
        this.atUsername = atUsername;
        this.atApiKey = atApiKey;
        this.atSender = atSender;
    }

    @Scheduled(fixedDelay = 30_000, initialDelay = 15_000)
    void deliver() {
        // No signed-in user here: the session is unfiltered and sees every org's outbox, which is what a sender needs.
        tx.executeWithoutResult(status -> {
            for (OutboxMessage m : outbox.findTop50ByStatusAndNextAttemptAtBeforeOrderByCreatedAt("PENDING", Instant.now())) {
                try {
                    boolean sent = "EMAIL".equals(m.channel) ? sendEmail(m) : sendSms(m);
                    m.status = sent ? "SENT" : "SKIPPED";
                    m.sentAt = sent ? Instant.now() : null;
                } catch (Exception e) {
                    m.attempts++;
                    m.lastError = String.valueOf(e.getMessage()).substring(0, Math.min(500, String.valueOf(e.getMessage()).length()));
                    m.status = m.attempts >= MAX_ATTEMPTS ? "FAILED" : "PENDING";
                    m.nextAttemptAt = Instant.now().plus(Duration.ofMinutes((long) Math.pow(2, m.attempts)));
                    // PR-09: no recipient or content in logs.
                    log.warn("Outbox delivery failed id={} channel={} attempt={}", m.getId(), m.channel, m.attempts);
                }
            }
        });
    }

    private boolean sendEmail(OutboxMessage m) {
        JavaMailSender sender = mail.getIfAvailable();
        if (sender == null) {
            log.info("Email not sent (MAIL_HOST not configured) id={}", m.getId());
            return false;
        }
        SimpleMailMessage msg = new SimpleMailMessage();
        msg.setFrom(mailFrom);
        msg.setTo(m.recipient);
        msg.setSubject(m.subject);
        msg.setText(m.body);
        sender.send(msg);
        return true;
    }

    private boolean sendSms(OutboxMessage m) throws Exception {
        if (atApiKey.isBlank() || atUsername.isBlank()) {
            log.info("SMS not sent (AT_API_KEY not configured) id={}", m.getId());
            return false;
        }
        String form = "username=" + enc(atUsername) + "&to=+" + enc(m.recipient) + "&message=" + enc(m.body)
                + (atSender.isBlank() ? "" : "&from=" + enc(atSender));
        HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.africastalking.com/version1/messaging"))
                .timeout(Duration.ofSeconds(20))
                .header("apiKey", atApiKey)
                .header("Accept", "application/json")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() >= 300) throw new IllegalStateException("SMS gateway returned " + res.statusCode());
        return true;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
