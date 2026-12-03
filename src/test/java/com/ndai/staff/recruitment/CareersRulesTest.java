package com.ndai.staff.recruitment;

import com.ndai.staff.recruitment.RecruitmentRecords.Job;
import com.ndai.staff.recruitment.RecruitmentRecords.JobStatus;
import com.ndai.staff.recruitment.RecruitmentRecords.Visibility;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CareersRulesTest {

    private static Job job(JobStatus status, Visibility visibility, Instant deadline) {
        Job j = new Job();
        j.status = status;
        j.visibility = visibility;
        j.deadlineAt = deadline;
        return j;
    }

    @Test
    void onlyPublishedPublicJobsBeforeTheDeadlineAreOpen() {
        Instant now = Instant.parse("2026-12-03T10:00:00Z");
        assertTrue(JobService.publiclyOpen(job(JobStatus.PUBLISHED, Visibility.PUBLIC, null), now));
        assertTrue(JobService.publiclyOpen(job(JobStatus.PUBLISHED, Visibility.BOTH, now.plusSeconds(60)), now));
        assertFalse(JobService.publiclyOpen(job(JobStatus.PUBLISHED, Visibility.INTERNAL, null), now));
        assertFalse(JobService.publiclyOpen(job(JobStatus.PUBLISHED, Visibility.PUBLIC, now), now));
        assertFalse(JobService.publiclyOpen(job(JobStatus.PAUSED, Visibility.PUBLIC, null), now));
        assertFalse(JobService.publiclyOpen(job(JobStatus.DRAFT, Visibility.PUBLIC, null), now));
    }

    @Test
    void webhookSignatureIsHmacOfTimestampDotBody() throws Exception {
        // Known value: HMAC-SHA256("secret", "1700000000.{}")
        javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec("secret".getBytes(), "HmacSHA256"));
        String expected = "sha256=" + java.util.HexFormat.of().formatHex(mac.doFinal("1700000000.{}".getBytes()));
        assertEquals(expected, Webhooks.signature("secret", "1700000000", "{}"));
        assertFalse(Webhooks.signature("other", "1700000000", "{}").equals(expected));
    }

    @Test
    void phonesKeepKenyanFormatAndAcceptOtherCountries() {
        assertEquals("254712345678", PublicCareersService.phone("0712 345 678"));
        assertEquals("+447911123456", PublicCareersService.phone("+44 7911 123456"));
        assertThrows(RuntimeException.class, () -> PublicCareersService.phone("12"));
    }
}
