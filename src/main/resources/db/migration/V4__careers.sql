-- Careers module: jobs, the public website API, applications, scoring, interviews, offers and the talent pool.
-- JSON is stored as text (parsed in the app), like the rest of the schema.

create table recruitment_settings (
    id                           uuid primary key,
    organization_id              uuid not null unique references organizations (id),
    approval_required            boolean not null default false,
    auto_reject_knockouts        boolean not null default false,
    shortlist_threshold          integer not null default 70,
    shortlist_multiplier         integer not null default 3,
    application_retention_months integer not null default 12,
    talent_pool_retention_months integer not null default 24,
    regret_delay_days            integer not null default 2,
    notify_manager_internal      boolean not null default false,
    default_weights              text not null,
    stage_template               text not null,
    email_templates              text not null,
    scorecard_criteria           text not null,
    privacy_notice               text,
    public_slug                  varchar(60) not null unique,
    careers_page_url             varchar(500),
    job_detail_url_pattern       varchar(500),
    custom_apply_domain          varchar(255) unique,
    webhook_url                  varchar(500),
    webhook_secret               text,
    branding                     text not null default '{}',
    created_at                   timestamptz not null default now(),
    updated_at                   timestamptz not null default now()
);

create table jobs (
    id                    uuid primary key,
    organization_id       uuid not null references organizations (id),
    slug                  varchar(160) not null,
    reference_code        varchar(40) not null,
    title                 varchar(160) not null,
    department_id         uuid references departments (id),
    position_id           uuid references positions (id),
    hiring_manager_id     uuid references employees (id),
    openings              integer not null default 1,
    filled_count          integer not null default 0,
    locations             text not null default '[]',
    workplace_type        varchar(10) not null default 'ONSITE',
    employment_type       varchar(20) not null default 'FULL_TIME',
    contract_months       integer,
    salary_min            numeric(19, 2),
    salary_max            numeric(19, 2),
    salary_currency       varchar(3) not null default 'KES',
    salary_period         varchar(10) not null default 'MONTH',
    show_salary           boolean not null default false,
    summary               varchar(300),
    description_html      text,
    requirements          text not null default '{}',
    requirements_version  integer not null default 1,
    scoring_weights       text not null,
    shortlist_threshold   integer not null default 70,
    shortlist_size        integer,
    visibility            varchar(10) not null default 'PUBLIC',
    status                varchar(20) not null default 'DRAFT',
    published_at          timestamptz,
    deadline_at           timestamptz,
    auto_close            boolean not null default true,
    target_start_date     date,
    auto_reject_knockouts boolean not null default false,
    blind_review          boolean not null default false,
    approved_by           uuid,
    approved_at           timestamptz,
    closed_at             timestamptz,
    created_by            uuid,
    created_at            timestamptz not null default now(),
    updated_at            timestamptz not null default now(),
    constraint uk_jobs_slug unique (organization_id, slug),
    constraint uk_jobs_reference unique (organization_id, reference_code)
);
create index ix_jobs_status on jobs (organization_id, status);

create table job_team (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    job_id          uuid not null references jobs (id) on delete cascade,
    employee_id     uuid not null references employees (id),
    role            varchar(20) not null,
    constraint uk_job_team unique (job_id, employee_id)
);

create table job_forms (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    job_id          uuid not null references jobs (id) on delete cascade,
    version         integer not null,
    definition      text not null,
    created_at      timestamptz not null default now(),
    constraint uk_job_forms unique (job_id, version)
);

create table job_stages (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    job_id          uuid not null references jobs (id) on delete cascade,
    name            varchar(60) not null,
    position        integer not null,
    kind            varchar(12) not null,
    candidate_label varchar(30) not null,
    email_template  varchar(40)
);
create index ix_job_stages_job on job_stages (job_id, position);

create table question_bank (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    label           varchar(255) not null,
    definition      text not null,
    created_at      timestamptz not null default now(),
    updated_at      timestamptz not null default now()
);

create table skills_dictionary (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    canonical       varchar(60) not null,
    label           varchar(80) not null,
    synonyms        text[] not null default '{}',
    constraint uk_skills_dictionary unique (organization_id, canonical)
);

create table candidates (
    id                  uuid primary key,
    organization_id     uuid not null references organizations (id),
    email               varchar(255) not null,
    first_name          varchar(80) not null,
    last_name           varchar(80) not null,
    phone               varchar(20),
    location            varchar(120),
    linkedin_url        varchar(500),
    portfolio_url       varchar(500),
    current_title       varchar(120),
    current_employer    varchar(120),
    years_experience    numeric(4, 1),
    skills              text[] not null default '{}',
    tags                text[] not null default '{}',
    talent_pool_consent boolean not null default false,
    consent_at          timestamptz,
    retention_until     timestamptz,
    renew_token_hash    varchar(64) unique,
    renewal_sent_at     timestamptz,
    source_first        varchar(20),
    employee_id         uuid references employees (id),
    anonymized_at       timestamptz,
    created_at          timestamptz not null default now(),
    updated_at          timestamptz not null default now()
);
create unique index uk_candidates_email on candidates (organization_id, lower(email));

create table applications (
    id                   uuid primary key,
    organization_id      uuid not null references organizations (id),
    candidate_id         uuid not null references candidates (id),
    job_id               uuid not null references jobs (id),
    form_version         integer not null,
    answers              text not null default '{}',
    stage_id             uuid not null references job_stages (id),
    source               varchar(20) not null,
    utm                  text,
    referrer_employee_id uuid references employees (id),
    reference_no         varchar(12) not null,
    status_token_hash    varchar(64) not null unique,
    eligibility          varchar(15) not null default 'ELIGIBLE',
    knockout_failures    text,
    match_score          integer,
    match_bucket         varchar(15),
    match_breakdown      text,
    scoring_version      varchar(20),
    cv_file_id           uuid references files (id),
    cv_text              text,
    cv_text_status       varchar(10),
    tags                 text[] not null default '{}',
    reviewer_id          uuid references employees (id),
    reject_reason        varchar(30),
    auto_reject_at       timestamptz,
    submitted_at         timestamptz not null,
    withdrawn_at         timestamptz,
    hired_at             timestamptz,
    employee_id          uuid references employees (id),
    invite_on            date,
    invited_at           timestamptz,
    delete_requested_at  timestamptz,
    anonymized_at        timestamptz,
    ip                   varchar(64),
    user_agent           varchar(255),
    created_at           timestamptz not null default now(),
    updated_at           timestamptz not null default now(),
    constraint uk_applications_once unique (job_id, candidate_id),
    constraint uk_applications_reference unique (organization_id, reference_no)
);
create index ix_applications_job on applications (job_id, stage_id);
create index ix_applications_candidate on applications (candidate_id);

create table application_files (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    application_id  uuid not null references applications (id) on delete cascade,
    kind            varchar(20) not null,
    file_id         uuid not null references files (id),
    question_key    varchar(60),
    created_at      timestamptz not null default now()
);

create table application_uploads (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    job_id          uuid not null references jobs (id),
    file_id         uuid not null references files (id),
    kind            varchar(10) not null,
    expires_at      timestamptz not null,
    used_at         timestamptz,
    created_at      timestamptz not null default now()
);

create table application_stage_history (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    application_id  uuid not null references applications (id) on delete cascade,
    from_stage_id   uuid references job_stages (id),
    to_stage_id     uuid not null references job_stages (id),
    reason          varchar(500),
    actor_id        uuid,
    at              timestamptz not null default now()
);
create index ix_stage_history_app on application_stage_history (application_id, at);

create table application_notes (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    application_id  uuid not null references applications (id) on delete cascade,
    author_id       uuid references employees (id),
    body            text not null,
    mentions        text[] not null default '{}',
    created_at      timestamptz not null default now(),
    updated_at      timestamptz not null default now()
);

create table interviews (
    id                  uuid primary key,
    organization_id     uuid not null references organizations (id),
    application_id      uuid not null references applications (id) on delete cascade,
    round               varchar(80) not null,
    starts_at           timestamptz not null,
    duration_min        integer not null,
    mode                varchar(10) not null,
    venue               varchar(255),
    meeting_url         varchar(500),
    status              varchar(12) not null default 'SCHEDULED',
    reminded_24h_at     timestamptz,
    reminded_1h_at      timestamptz,
    scorecard_nudged_at timestamptz,
    created_by          uuid,
    created_at          timestamptz not null default now(),
    updated_at          timestamptz not null default now()
);
create index ix_interviews_starts on interviews (organization_id, starts_at);

create table interview_panelists (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    interview_id    uuid not null references interviews (id) on delete cascade,
    employee_id     uuid not null references employees (id),
    constraint uk_interview_panelists unique (interview_id, employee_id)
);

create table scorecards (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    interview_id    uuid not null references interviews (id) on delete cascade,
    employee_id     uuid not null references employees (id),
    ratings         text not null default '{}',
    recommendation  varchar(12),
    comments        text,
    submitted_at    timestamptz,
    created_at      timestamptz not null default now(),
    updated_at      timestamptz not null default now(),
    constraint uk_scorecards unique (interview_id, employee_id)
);

create table offers (
    id                  uuid primary key,
    organization_id     uuid not null references organizations (id),
    application_id      uuid not null references applications (id),
    position_id         uuid references positions (id),
    position_title      varchar(160) not null,
    salary              numeric(19, 2) not null,
    currency            varchar(3) not null default 'KES',
    start_date          date not null,
    contract_type       varchar(20) not null,
    probation_months    integer not null default 0,
    expires_at          timestamptz not null,
    status              varchar(12) not null default 'DRAFT',
    letter_file_id      uuid references files (id),
    decision_token_hash varchar(64) unique,
    decided_at          timestamptz,
    decision_ip         varchar(64),
    approved_by         uuid,
    sent_at             timestamptz,
    created_by          uuid,
    created_at          timestamptz not null default now(),
    updated_at          timestamptz not null default now()
);

create table candidate_emails (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    application_id  uuid references applications (id) on delete cascade,
    template_key    varchar(40) not null,
    recipient       varchar(255) not null,
    subject         varchar(255) not null,
    body            text not null,
    send_after      timestamptz not null default now(),
    sent_at         timestamptz,
    status          varchar(12) not null,
    created_at      timestamptz not null default now()
);
create index ix_candidate_emails_due on candidate_emails (status, send_after);

create table referral_codes (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    employee_id     uuid not null references employees (id),
    code            varchar(20) not null,
    constraint uk_referral_employee unique (organization_id, employee_id),
    constraint uk_referral_code unique (organization_id, code)
);

create table webhook_deliveries (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    event           varchar(30) not null,
    payload         text not null,
    attempt         integer not null default 0,
    status          varchar(10) not null default 'PENDING',
    status_code     integer,
    last_error      varchar(500),
    next_retry_at   timestamptz not null default now(),
    delivered_at    timestamptz,
    created_at      timestamptz not null default now()
);
create index ix_webhook_deliveries_due on webhook_deliveries (status, next_retry_at);
