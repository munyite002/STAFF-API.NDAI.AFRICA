-- Everything after phase 1-3: files, contracts, statutory, reviews, discipline, policies, lifecycle,
-- company, inbox, auth hardening, attendance capture. Applied migrations are never edited.

-- ---------- Org settings ----------
alter table organizations
    add column carry_forward_cap          numeric(5, 2) not null default 10,
    add column carry_forward_expiry_months integer      not null default 6,
    add column payout_divisor             integer       not null default 22,
    add column max_concurrent_out_pct     integer       not null default 30,
    add column it_assignee_id             uuid,
    add column review_calibration         boolean       not null default false,
    add column privacy_notice_version     integer       not null default 1,
    add column privacy_notice_text        text          not null default 'We process your personal data to run employment: payroll, leave, attendance, performance and legal obligations under Kenyan law. Only people who need it can see it, and you can export your data at any time.',
    add column hosting_region             varchar(60),
    add column retention_years            integer       not null default 7,
    add column birthday_posts             boolean       not null default true;

-- ---------- Auth ----------
alter table users
    add column totp_secret         varchar(255),
    add column totp_pending_secret varchar(255),
    add column totp_enabled        boolean not null default false,
    add column totp_last_step      bigint,
    add column failed_attempts     integer not null default 0,
    add column locked_until        timestamptz,
    add column email_verified_at   timestamptz;

create table refresh_tokens (
    id            uuid primary key,
    user_id       uuid not null references users (id),
    membership_id uuid not null references memberships (id),
    family_id     uuid not null,
    token_hash    varchar(64) not null unique,
    expires_at    timestamptz not null,
    revoked_at    timestamptz,
    replaced_at   timestamptz,
    user_agent    varchar(255),
    ip            varchar(45),
    created_at    timestamptz not null default now()
);
create index ix_refresh_tokens_family on refresh_tokens (family_id);
create index ix_refresh_tokens_user on refresh_tokens (user_id);

-- Invite, password reset, email verification. Single-use and hashed.
create table auth_tokens (
    id              uuid primary key,
    purpose         varchar(20) not null,
    token_hash      varchar(64) not null unique,
    user_id         uuid references users (id),
    organization_id uuid references organizations (id),
    employee_id     uuid references employees (id),
    roles           text[],
    expires_at      timestamptz not null,
    used_at         timestamptz,
    created_at      timestamptz not null default now()
);

create table recovery_codes (
    id         uuid primary key,
    user_id    uuid not null references users (id),
    code_hash  varchar(64) not null,
    used_at    timestamptz,
    created_at timestamptz not null default now()
);

create table privacy_acknowledgements (
    id              uuid primary key,
    user_id         uuid not null references users (id),
    organization_id uuid not null references organizations (id),
    version         integer not null,
    ip              varchar(45),
    acknowledged_at timestamptz not null default now(),
    constraint uk_privacy_ack unique (user_id, organization_id, version)
);

create table api_keys (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    name            varchar(80) not null,
    prefix          varchar(16) not null unique,
    key_hash        varchar(64) not null,
    scopes          varchar(100) not null default 'attendance:write',
    last_used_at    timestamptz,
    revoked_at      timestamptz,
    created_at      timestamptz not null default now()
);

-- ---------- People extras ----------
alter table employees
    add column address        varchar(255),
    add column county         varchar(60),
    add column skills         varchar(500),
    add column linkedin       varchar(255),
    add column tshirt_size    varchar(10),
    add column dietary_notes  varchar(255),
    add column photo_file_id  uuid,
    add column anonymized_at  timestamptz;

alter table locations
    add column lat           numeric(9, 6),
    add column lng           numeric(9, 6),
    add column radius_m      integer,
    add column ip_allowlist  varchar(1000),
    add column require_check boolean not null default false;

alter table holidays alter column date drop not null;
alter table holidays add column confirmed boolean not null default true;

create table work_schedules (
    id               uuid primary key,
    organization_id  uuid not null references organizations (id),
    name             varchar(80) not null,
    work_days        varchar(80) not null,
    start_time       time not null,
    end_time         time not null,
    grace_minutes    integer not null,
    half_day_minutes integer not null,
    created_at       timestamptz not null default now()
);

-- Effective-dated, so a change never rewrites a past day (OR-04).
create table employee_schedules (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    employee_id     uuid not null references employees (id),
    schedule_id     uuid not null references work_schedules (id),
    effective_from  date not null,
    created_at      timestamptz not null default now(),
    constraint uk_employee_schedules unique (employee_id, effective_from)
);

create table files (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    storage_key     varchar(64)  not null unique,
    filename        varchar(255) not null,
    mime            varchar(100) not null,
    size            bigint       not null,
    sha256          varchar(64)  not null,
    uploaded_by     uuid,
    created_at      timestamptz  not null default now()
);

create table employee_documents (
    id                  uuid primary key,
    organization_id     uuid not null references organizations (id),
    employee_id         uuid not null references employees (id),
    category            varchar(40)  not null,
    title               varchar(200) not null,
    file_id             uuid not null references files (id),
    version             integer not null default 1,
    issue_date          date,
    expiry_date         date,
    confidential        boolean not null default false,
    visible_to_employee boolean not null default true,
    uploaded_by         uuid,
    deleted_at          timestamptz,
    created_at          timestamptz not null default now()
);
create index ix_documents_employee on employee_documents (organization_id, employee_id);

create table required_documents (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    contract_type   varchar(20) not null,
    category        varchar(40) not null,
    constraint uk_required_documents unique (organization_id, contract_type, category)
);

create table contracts (
    id                    uuid primary key,
    organization_id       uuid not null references organizations (id),
    employee_id           uuid not null references employees (id),
    type                  varchar(20) not null,
    start_date            date not null,
    end_date              date,
    probation_months      integer not null default 0,
    probation_end_date    date,
    probation_extended_to date,
    notice_days           integer not null default 30,
    basic_pay             numeric(19, 2),
    currency              varchar(3) not null default 'KES',
    pay_frequency         varchar(20) not null default 'MONTHLY',
    document_id           uuid references employee_documents (id),
    is_current            boolean not null default true,
    created_at            timestamptz not null default now(),
    version               integer not null default 0,
    check (end_date is null or end_date > start_date)
);
-- PE-12: exactly one current contract per employee.
create unique index uk_contracts_current on contracts (employee_id) where is_current;

create table probation_recommendations (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    contract_id     uuid not null references contracts (id),
    recommended_by  uuid not null,
    decision        varchar(20) not null,
    comment         varchar(1000),
    created_at      timestamptz not null default now()
);

create table exits (
    id               uuid primary key,
    organization_id  uuid not null references organizations (id),
    employee_id      uuid not null unique references employees (id),
    exit_type        varchar(20) not null,
    reason           varchar(1000),
    last_working_day date not null,
    rehire_eligible  boolean not null default true,
    final_leave_days numeric(6, 2),
    suggested_payout numeric(19, 2),
    notes            varchar(2000),
    created_by       uuid,
    created_at       timestamptz not null default now()
);

-- Values marked enc are AES-256-GCM ciphertext.
create table employee_statutory (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    employee_id     uuid not null unique references employees (id),
    id_type         varchar(20),
    national_id     varchar(255), -- enc
    kra_pin         varchar(255), -- enc
    nssf_no         varchar(255), -- enc
    sha_no          varchar(255), -- enc
    nita_no         varchar(255), -- enc
    payout_method   varchar(10),
    bank_name       varchar(120),
    bank_branch     varchar(120),
    bank_account    varchar(255), -- enc
    mpesa_number    varchar(255), -- enc
    updated_at      timestamptz not null default now()
);

create table profile_change_requests (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    employee_id     uuid not null references employees (id),
    field           varchar(30) not null,
    old_value       varchar(1000), -- enc
    new_value       varchar(1000) not null, -- enc
    status          varchar(20) not null,
    comment         varchar(500),
    reviewed_by     uuid,
    reviewed_at     timestamptz,
    created_at      timestamptz not null default now()
);
-- PE-17: one pending request per field per person.
create unique index uk_pcr_pending on profile_change_requests (employee_id, field) where status = 'PENDING';

-- ---------- Leave extras ----------
alter table leave_requests
    add column original_end date,
    add column recalled_at  timestamptz;

drop index uk_leave_ledger_accrual;
create unique index uk_leave_ledger_once on leave_ledger (employee_id, leave_type_id, period, entry_type)
    where entry_type in ('ACCRUAL', 'GRANT', 'CARRY_FORWARD', 'EXPIRY');

create table leave_delegations (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    delegator_id    uuid not null references employees (id),
    delegate_id     uuid not null references employees (id),
    from_date       date not null,
    to_date         date not null,
    created_at      timestamptz not null default now(),
    check (to_date >= from_date),
    check (delegator_id <> delegate_id)
);

create table ical_tokens (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    employee_id     uuid not null unique references employees (id),
    token_hash      varchar(64) not null unique,
    created_at      timestamptz not null default now()
);

-- ---------- Attendance extras ----------
alter table attendance_punches add column device_id uuid;
create unique index uk_punches_once on attendance_punches (employee_id, ts, source);

alter table absence_notices
    add column reclassified_reason  varchar(500),
    add column converted_request_id uuid references leave_requests (id);

create table attendance_devices (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    name            varchar(80) not null,
    serial          varchar(80) not null,
    location_id     uuid references locations (id),
    created_at      timestamptz not null default now(),
    constraint uk_devices_serial unique (organization_id, serial)
);

create table device_user_map (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    device_id       uuid not null references attendance_devices (id),
    device_user_id  varchar(40) not null,
    employee_id     uuid not null references employees (id),
    constraint uk_device_user unique (device_id, device_user_id)
);

-- AT-06: punches from unknown device users wait here for a mapping.
create table unmapped_punches (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    device_id       uuid not null references attendance_devices (id),
    device_user_id  varchar(40) not null,
    ts              timestamptz not null,
    direction       varchar(5) not null,
    created_at      timestamptz not null default now(),
    constraint uk_unmapped_once unique (device_id, device_user_id, ts)
);

create table attendance_corrections (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    employee_id     uuid not null references employees (id),
    date            date not null,
    status_override varchar(30),
    first_in        time,
    last_out        time,
    reason          varchar(500) not null,
    state           varchar(20) not null,
    proposed_by     uuid not null,
    decided_by      uuid,
    decided_at      timestamptz,
    created_at      timestamptz not null default now()
);
create index ix_corrections_employee on attendance_corrections (organization_id, employee_id, date);

create table remote_work_requests (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    employee_id     uuid not null references employees (id),
    date            date not null,
    note            varchar(500),
    status          varchar(20) not null,
    decided_by      uuid,
    decided_at      timestamptz,
    created_at      timestamptz not null default now(),
    constraint uk_remote_day unique (employee_id, date)
);

-- Upload previews (attendance CSV, review scoresheets) waiting for commit.
create table imports (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    kind            varchar(30) not null,
    status          varchar(20) not null,
    payload         text not null,
    file_id         uuid references files (id),
    created_by      uuid,
    created_at      timestamptz not null default now(),
    committed_at    timestamptz
);

-- ---------- Inbox ----------
create table tasks (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    assignee_id     uuid references employees (id),
    assignee_role   varchar(20),
    subject_id      uuid, -- the employee the task is about; never shown to them as their own approval
    type            varchar(20) not null,
    title           varchar(200) not null,
    detail          varchar(1000),
    link            varchar(255),
    resource_type   varchar(40),
    resource_id     uuid,
    due_date        date,
    done_at         timestamptz,
    done_by         uuid,
    created_at      timestamptz not null default now(),
    check (assignee_id is not null or assignee_role is not null)
);
create index ix_tasks_assignee on tasks (organization_id, assignee_id, done_at);
create index ix_tasks_resource on tasks (organization_id, resource_type, resource_id);

create table notifications (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    employee_id     uuid not null references employees (id),
    type            varchar(40) not null,
    title           varchar(200) not null,
    body            varchar(1000),
    link            varchar(255),
    read_at         timestamptz,
    created_at      timestamptz not null default now()
);
create index ix_notifications_employee on notifications (organization_id, employee_id, created_at desc);

create table outbox (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    channel         varchar(10) not null,
    recipient       varchar(255) not null,
    subject         varchar(255),
    body            text not null,
    status          varchar(20) not null,
    attempts        integer not null default 0,
    next_attempt_at timestamptz not null default now(),
    last_error      varchar(500),
    sent_at         timestamptz,
    created_at      timestamptz not null default now()
);
create index ix_outbox_due on outbox (status, next_attempt_at);

create table notification_preferences (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    employee_id     uuid not null unique references employees (id),
    email_off       text[] not null default '{}',
    created_at      timestamptz not null default now()
);

create table notification_channels (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    event           varchar(40) not null,
    email           boolean not null,
    sms             boolean not null,
    constraint uk_notification_channels unique (organization_id, event)
);

create table email_templates (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    key             varchar(40) not null,
    subject         varchar(255) not null,
    body            text not null,
    constraint uk_email_templates unique (organization_id, key)
);

-- ---------- Reviews ----------
create table review_templates (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    family_id       uuid not null,
    version         integer not null,
    name            varchar(120) not null,
    department_ids  varchar(2000),
    definition      text not null,
    active          boolean not null default true,
    used            boolean not null default false,
    created_at      timestamptz not null default now(),
    constraint uk_template_version unique (family_id, version)
);

create table review_cycles (
    id               uuid primary key,
    organization_id  uuid not null references organizations (id),
    name             varchar(120) not null,
    type             varchar(20) not null,
    period_start     date not null,
    period_end       date not null,
    template_id      uuid not null references review_templates (id),
    department_ids   varchar(2000) not null,
    due_date         date,
    signoff_due_date date,
    status           varchar(20) not null,
    calibration      boolean not null default false,
    created_at       timestamptz not null default now(),
    check (period_end >= period_start)
);

create table reviews (
    id                         uuid primary key,
    organization_id            uuid not null references organizations (id),
    cycle_id                   uuid not null references review_cycles (id),
    employee_id                uuid not null references employees (id),
    reviewer_id                uuid references employees (id),
    template_id                uuid not null references review_templates (id),
    inputs                     text,
    attendance_override_reason varchar(500),
    attendance_provisional     boolean not null default false,
    scores                     text not null default '{}',
    self_assessment            text,
    attendance_score           integer,
    final_score                integer,
    rating                     varchar(60),
    flags                      text not null default '[]',
    manager_comments           text,
    employee_comments          text,
    dispute_comment            varchar(2000),
    follow_up_date             date,
    status                     varchar(20) not null,
    source                     varchar(10) not null default 'APP',
    offline_signed             boolean not null default false,
    content_hash               varchar(64),
    attendance_changed         boolean not null default false,
    created_at                 timestamptz not null default now(),
    updated_at                 timestamptz not null default now(),
    version                    integer not null default 0,
    constraint uk_reviews_cycle_employee unique (cycle_id, employee_id)
);

create table review_actions (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    review_id       uuid not null references reviews (id),
    text            varchar(1000) not null,
    owner_id        uuid references employees (id),
    due_date        date,
    done_at         timestamptz,
    created_at      timestamptz not null default now()
);

create table review_signatures (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    review_id       uuid not null references reviews (id),
    signer_id       uuid not null references employees (id),
    role            varchar(10) not null,
    typed_name      varchar(200) not null,
    signed_at       timestamptz not null default now(),
    ip              varchar(45),
    user_agent      varchar(255),
    content_hash    varchar(64) not null,
    voided_at       timestamptz
);

-- RV-18: a band and a flag asking for the same action make it once.
create table review_effects (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    review_id       uuid not null references reviews (id),
    action          varchar(20) not null,
    created_at      timestamptz not null default now(),
    constraint uk_review_effects unique (review_id, action)
);

-- ---------- PIPs and warnings ----------
create table pips (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    employee_id     uuid not null references employees (id),
    review_id       uuid references reviews (id),
    owner_id        uuid references employees (id),
    start_date      date,
    end_date        date,
    goals           text not null default '[]',
    status          varchar(20) not null,
    outcome_note    varchar(2000),
    created_by      uuid,
    created_at      timestamptz not null default now(),
    version         integer not null default 0
);

create table pip_checkins (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    pip_id          uuid not null references pips (id),
    date            date not null,
    notes           varchar(2000),
    progress        text not null default '[]',
    by_id           uuid not null,
    created_at      timestamptz not null default now()
);

create table warnings (
    id                 uuid primary key,
    organization_id    uuid not null references organizations (id),
    employee_id        uuid not null references employees (id),
    type               varchar(20) not null,
    reason_category    varchar(20) not null,
    description        varchar(4000) not null,
    review_id          uuid references reviews (id),
    issued_by          uuid,
    issued_at          timestamptz,
    expires_at         date,
    status             varchar(20) not null,
    letter_document_id uuid references employee_documents (id),
    employee_response  varchar(2000),
    acknowledged_at    timestamptz,
    withdrawn_reason   varchar(500),
    created_by         uuid,
    created_at         timestamptz not null default now(),
    version            integer not null default 0
);

-- ---------- Policies ----------
create table policies (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    kind            varchar(10) not null,
    title           varchar(200) not null,
    category        varchar(80),
    department_ids  varchar(2000),
    owner_id        uuid references employees (id),
    requires_ack    boolean not null default false,
    ack_due         date,
    review_by       date,
    tags            varchar(255),
    deleted_at      timestamptz,
    created_at      timestamptz not null default now()
);

create table policy_versions (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    policy_id       uuid not null references policies (id),
    version         integer not null,
    body            text not null,
    format          varchar(10) not null default 'text',
    file_id         uuid references files (id),
    effective_date  date,
    material_change boolean not null default true,
    note            varchar(500),
    published_at    timestamptz,
    created_at      timestamptz not null default now(),
    constraint uk_policy_version unique (policy_id, version)
);

create table policy_acknowledgements (
    id                uuid primary key,
    organization_id   uuid not null references organizations (id),
    policy_id         uuid not null references policies (id),
    policy_version_id uuid not null references policy_versions (id),
    version           integer not null,
    employee_id       uuid not null references employees (id),
    ip                varchar(45),
    acknowledged_at   timestamptz not null default now(),
    constraint uk_policy_ack unique (policy_version_id, employee_id)
);

-- ---------- Lifecycle ----------
create table checklist_templates (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    kind            varchar(20) not null,
    name            varchar(120) not null,
    tasks           text not null,
    is_default      boolean not null default false,
    created_at      timestamptz not null default now()
);

create table checklists (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    employee_id     uuid not null references employees (id),
    template_id     uuid references checklist_templates (id),
    kind            varchar(20) not null,
    status          varchar(20) not null,
    anchor_date     date not null,
    created_at      timestamptz not null default now()
);
-- LC-01: one running checklist per person and kind.
create unique index uk_checklists_open on checklists (employee_id, kind) where status = 'OPEN';

create table checklist_tasks (
    id                uuid primary key,
    organization_id   uuid not null references organizations (id),
    checklist_id      uuid not null references checklists (id),
    title             varchar(200) not null,
    assignee_role     varchar(20) not null,
    assignee_id       uuid references employees (id),
    due_date          date,
    requires_document boolean not null default false,
    clearance         boolean not null default false,
    auto_policies     boolean not null default false,
    document_id       uuid references employee_documents (id),
    done_at           timestamptz,
    done_by           uuid,
    sort              integer not null default 0
);

create table assets (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    name            varchar(120) not null,
    tag             varchar(40) not null,
    serial          varchar(80),
    category        varchar(60),
    condition       varchar(40),
    status          varchar(20) not null,
    assigned_to     uuid references employees (id),
    created_at      timestamptz not null default now(),
    version         integer not null default 0,
    constraint uk_assets_tag unique (organization_id, tag)
);

create table asset_assignments (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    asset_id        uuid not null references assets (id),
    employee_id     uuid not null references employees (id),
    assigned_at     timestamptz not null default now(),
    returned_at     timestamptz,
    condition_out   varchar(40),
    condition_in    varchar(40),
    created_by      uuid
);

-- ---------- Company ----------
create table announcements (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    title           varchar(200) not null,
    body            text not null,
    department_ids  varchar(2000),
    pinned          boolean not null default false,
    publish_at      timestamptz not null default now(),
    expire_at       timestamptz,
    require_read    boolean not null default false,
    created_by      uuid,
    created_at      timestamptz not null default now()
);

create table announcement_reads (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    announcement_id uuid not null references announcements (id),
    employee_id     uuid not null references employees (id),
    read_at         timestamptz not null default now(),
    constraint uk_announcement_reads unique (announcement_id, employee_id)
);

create table calendar_events (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    title           varchar(200) not null,
    start_date      date not null,
    end_date        date not null,
    description     varchar(2000),
    created_at      timestamptz not null default now(),
    check (end_date >= start_date)
);

-- ---------- Privacy ----------
create table breaches (
    id                uuid primary key,
    organization_id   uuid not null references organizations (id),
    occurred_on       date not null,
    discovered_on     date not null,
    scope             varchar(4000) not null,
    actions           varchar(4000),
    notified_odpc     boolean not null default false,
    notified_subjects boolean not null default false,
    status            varchar(20) not null,
    created_by        uuid,
    created_at        timestamptz not null default now()
);
