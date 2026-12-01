package com.ndai.staff.leave;

import com.ndai.staff.org.Organization;
import com.ndai.staff.org.OrganizationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.YearMonth;

/** 00:05 on the 1st: accrue the month that just closed, per org, each in its own transaction. */
@Component
class AccrualJob {

    private static final Logger log = LoggerFactory.getLogger(AccrualJob.class);

    private final OrganizationRepository orgs;
    private final LeaveService leave;

    AccrualJob(OrganizationRepository orgs, LeaveService leave) {
        this.orgs = orgs;
        this.leave = leave;
    }

    // ponytail: one cron in Nairobi time for every org; per-org timezones need a dispatcher (JB-01) once orgs span zones.
    @Scheduled(cron = "0 5 0 1 * *", zone = "Africa/Nairobi")
    void run() {
        for (Organization org : orgs.findAll()) {
            try {
                var result = leave.runAccrual(org.getId(), YearMonth.now(org.zone()).minusMonths(1));
                log.info("Leave accrual org={} {}", org.getId(), result);
            } catch (RuntimeException e) {
                log.error("Leave accrual failed for org={}", org.getId(), e);
            }
        }
    }
}
