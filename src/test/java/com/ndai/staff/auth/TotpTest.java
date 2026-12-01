package com.ndai.staff.auth;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class TotpTest {

    /** RFC 6238 appendix B, SHA-1, secret "12345678901234567890". */
    private static final String RFC_SECRET = Totp.base32("12345678901234567890".getBytes(StandardCharsets.US_ASCII));

    @Test
    void matches_rfc_6238_test_vectors() {
        assertEquals("287082", Totp.code(RFC_SECRET, 59 / 30));
        assertEquals("081804", Totp.code(RFC_SECRET, 1111111109L / 30));
        assertEquals("005924", Totp.code(RFC_SECRET, 1234567890L / 30));
    }

    @Test
    void AU_09_allows_one_step_of_drift_and_refuses_replay() {
        Instant now = Instant.ofEpochSecond(1234567890L);
        long step = Totp.step(now);
        String previous = Totp.code(RFC_SECRET, step - 1);
        assertEquals(step - 1, Totp.verify(RFC_SECRET, previous, now, null));
        assertEquals(-1, Totp.verify(RFC_SECRET, Totp.code(RFC_SECRET, step - 2), now, null));
        assertEquals(-1, Totp.verify(RFC_SECRET, previous, now, step - 1)); // already used
    }

    @Test
    void base32_round_trips() {
        byte[] b = {1, 2, 3, 4, 5, (byte) 250, 0, 9, 10, 11};
        assertArrayEquals(b, Totp.unbase32(Totp.base32(b)));
    }
}
