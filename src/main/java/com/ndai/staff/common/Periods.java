package com.ndai.staff.common;

import java.time.YearMonth;
import java.time.format.DateTimeParseException;

public final class Periods {

    private Periods() {
    }

    /** "2026-11" to YearMonth, or VALIDATION_FAILED. */
    public static YearMonth parse(String period) {
        try {
            return YearMonth.parse(period);
        } catch (DateTimeParseException | NullPointerException e) {
            throw ApiException.badRequest("period must be YYYY-MM");
        }
    }
}
