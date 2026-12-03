package com.ndai.staff.recruitment;

import com.ndai.staff.common.ApiException;
import com.ndai.staff.recruitment.RecruitmentRecords.Application;
import com.ndai.staff.recruitment.RecruitmentRecords.ApplicationRepo;
import com.ndai.staff.recruitment.RecruitmentRecords.Job;
import com.ndai.staff.recruitment.RecruitmentRecords.JobRepo;
import com.ndai.staff.recruitment.RecruitmentRecords.PanelistRepo;
import com.ndai.staff.recruitment.RecruitmentRecords.TeamRepo;
import com.ndai.staff.recruitment.RecruitmentRecords.TeamRole;
import com.ndai.staff.security.CurrentUser;
import com.ndai.staff.security.Role;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Who may do what in recruitment (spec 9.2). Org Admin, HR and Recruiter see everything; a hiring manager sees their own
 * jobs; an interviewer sees only candidates they are on the panel for; Finance and other staff see nothing. Records the
 * caller may not see answer 404, so ids can't be probed.
 */
@Component
class Access {

    enum Level { NONE, INTERVIEWER, HIRING_MANAGER, RECRUITER }

    private final JobRepo jobs;
    private final ApplicationRepo applications;
    private final TeamRepo team;
    private final PanelistRepo panelists;

    Access(JobRepo jobs, ApplicationRepo applications, TeamRepo team, PanelistRepo panelists) {
        this.jobs = jobs;
        this.applications = applications;
        this.team = team;
        this.panelists = panelists;
    }

    static boolean recruiter(CurrentUser u) {
        return u.isHr() || u.has(Role.RECRUITER);
    }

    static void requireRecruiter() {
        if (!recruiter(CurrentUser.get())) throw ApiException.forbidden();
    }

    Level level(Job j) {
        CurrentUser u = CurrentUser.get();
        if (recruiter(u)) return Level.RECRUITER;
        UUID me = u.employeeId();
        if (me == null) return Level.NONE;
        if (me.equals(j.hiringManagerId)) return Level.HIRING_MANAGER;
        return team.findByJobId(j.getId()).stream().filter(m -> me.equals(m.employeeId)).findFirst()
                .map(m -> m.role == TeamRole.RECRUITER ? Level.RECRUITER
                        : m.role == TeamRole.HIRING_MANAGER ? Level.HIRING_MANAGER : Level.INTERVIEWER)
                .orElse(Level.NONE);
    }

    Job job(UUID id) {
        return jobs.findInOrg(id).orElseThrow(() -> ApiException.notFound("Job"));
    }

    /** A job the caller can see (hiring manager or better). */
    Job jobToView(UUID id) {
        Job j = job(id);
        if (level(j).compareTo(Level.HIRING_MANAGER) < 0) throw ApiException.notFound("Job");
        return j;
    }

    /** A job the caller can change: recruiters, or the hiring manager while it is a draft of theirs. */
    Job jobToManage(UUID id) {
        Job j = jobToView(id);
        if (level(j) != Level.RECRUITER && !(j.status == RecruitmentRecords.JobStatus.DRAFT && CurrentUser.get().isSelf(j.hiringManagerId))) {
            throw ApiException.forbidden();
        }
        return j;
    }

    Job jobAsRecruiter(UUID id) {
        Job j = jobToView(id);
        if (level(j) != Level.RECRUITER) throw ApiException.forbidden();
        return j;
    }

    record Seen(Application application, Job job, Level level) {
    }

    /** An application and how much of it the caller may see; interviewers only if they are on its panel. */
    Seen application(UUID id) {
        Application a = applications.findInOrg(id).orElseThrow(() -> ApiException.notFound("Application"));
        Job j = job(a.jobId);
        Level l = level(j);
        if (l.compareTo(Level.HIRING_MANAGER) < 0) {
            UUID me = CurrentUser.get().employeeId();
            if (me == null || !panelists.onPanel(a.getId(), me)) throw ApiException.notFound("Application");
            l = Level.INTERVIEWER;
        }
        return new Seen(a, j, l);
    }

    Seen applicationAsRecruiter(UUID id) {
        Seen s = application(id);
        if (s.level() != Level.RECRUITER) throw ApiException.forbidden();
        return s;
    }
}
