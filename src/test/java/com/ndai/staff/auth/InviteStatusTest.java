package com.ndai.staff.auth;

import com.ndai.staff.auth.AuthDtos.InviteStatus;
import com.ndai.staff.auth.AuthRecords.AuthToken;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;

class InviteStatusTest {

    private final Instant now = Instant.parse("2026-12-03T08:00:00Z");

    private AuthToken invite(Instant expiresAt, Instant usedAt) {
        AuthToken t = new AuthToken();
        t.expiresAt = expiresAt;
        t.usedAt = usedAt;
        return t;
    }

    @Test
    void unusedAndInTimeIsPending() {
        assertEquals(InviteStatus.PENDING, MemberController.inviteStatus(invite(now.plus(Duration.ofDays(1)), null), now));
    }

    @Test
    void pastExpiryIsExpired() {
        assertEquals(InviteStatus.EXPIRED, MemberController.inviteStatus(invite(now.minusSeconds(1), null), now));
    }

    @Test
    void cancelledIsExpired() {
        assertEquals(InviteStatus.EXPIRED, MemberController.inviteStatus(invite(now.plus(Duration.ofDays(1)), now), now));
    }
}
