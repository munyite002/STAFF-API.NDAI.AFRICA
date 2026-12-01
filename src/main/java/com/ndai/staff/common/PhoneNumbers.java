package com.ndai.staff.common;

import java.util.Optional;
import java.util.regex.Pattern;

/** Kenyan mobile numbers stored as MSISDN: 2547XXXXXXXX / 2541XXXXXXXX. */
public final class PhoneNumbers {

    private static final Pattern MSISDN = Pattern.compile("^254[17]\\d{8}$");

    private PhoneNumbers() {
    }

    /** Accepts 07.., 01.., 7.., 1.., +254.., 254.. with spaces, dashes or brackets. */
    public static Optional<String> normalize(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String digits = raw.replaceAll("[\\s\\-().]", "");
        if (digits.startsWith("+")) {
            digits = digits.substring(1);
        }
        if (digits.length() == 10 && digits.startsWith("0")) {
            digits = "254" + digits.substring(1);
        } else if (digits.length() == 9 && (digits.startsWith("7") || digits.startsWith("1"))) {
            digits = "254" + digits;
        }
        return MSISDN.matcher(digits).matches() ? Optional.of(digits) : Optional.empty();
    }

    /** Null or blank stays null; anything else must be a valid Kenyan mobile. */
    public static String optional(String raw) {
        return raw == null || raw.isBlank() ? null : require(raw);
    }

    public static String require(String raw) {
        return normalize(raw).orElseThrow(() ->
                new IllegalArgumentException("Invalid Kenyan mobile number: use 07XXXXXXXX, 01XXXXXXXX or 254XXXXXXXXX"));
    }
}
