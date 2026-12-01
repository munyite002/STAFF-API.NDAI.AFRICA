package com.ndai.staff.inbox;

/** CO-02. Only PROFILE and FOLLOWUP tasks can be ticked by hand; the rest complete when their action happens. */
public enum TaskType {
    APPROVAL, ACK, REVIEW, PROFILE, PROBATION, CHECKLIST, FOLLOWUP;

    boolean manual() {
        return this == PROFILE || this == FOLLOWUP;
    }
}
