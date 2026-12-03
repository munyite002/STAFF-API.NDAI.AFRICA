package com.ndai.staff.inbox;

/**
 * Notification events (spec 12.2). In-app always; email and SMS by org channel setting, then the person's preference.
 * Locked events always email (OR-10). Titles stay generic: no health, disciplinary or score detail leaves by email/SMS (CO-06).
 */
public enum Event {
    LEAVE_SUBMITTED(true, false, false),
    LEAVE_DECIDED(true, false, false),
    ABSENCE_NOTICE(false, false, false),
    PROFILE_CHANGE(false, false, false),
    POLICY_PUBLISHED(true, false, false),
    POLICY_REMINDER(true, false, false),
    REVIEW_SHARED(true, false, false),
    REVIEW_DISPUTED(true, false, false),
    REVIEW_SIGNED(true, false, true),
    WARNING_ISSUED(true, false, true),
    PIP(true, false, false),
    STATUS_CHANGE(true, false, true),
    CHECKLIST_TASK(false, false, false),
    ACCOUNT(true, false, true),
    GENERAL(false, false, false),
    RECRUITMENT(false, false, false),
    INTERVIEW(true, false, false);

    final boolean emailByDefault;
    final boolean smsByDefault;
    /** Email can't be switched off for these. */
    final boolean locked;

    Event(boolean emailByDefault, boolean smsByDefault, boolean locked) {
        this.emailByDefault = emailByDefault;
        this.smsByDefault = smsByDefault;
        this.locked = locked;
    }
}
