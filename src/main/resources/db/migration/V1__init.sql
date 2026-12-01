-- Applied migrations are never edited. Every schema change is a new V<n>__<what>.sql.
-- Every tenant table carries organization_id; Hibernate's @TenantId filters on it.

-- ---------- Global tables ----------
create table organizations (
    id                     uuid primary key,
    name                   varchar(160) not null,
    slug                   varchar(60)  not null unique check (slug ~ '^[a-z0-9-]+$'),
    timezone               varchar(40)  not null default 'Africa/Nairobi',
    currency               varchar(3)   not null default 'KES',
    employee_number_prefix varchar(10)  not null default 'EMP',
    employee_counter       integer      not null default 0,
    work_days              varchar(40)  not null default 'MONDAY,TUESDAY,WEDNESDAY,THURSDAY,FRIDAY',
    work_start             time         not null default '08:00',
    work_end               time         not null default '17:00',
    grace_minutes          integer      not null default 15,
    half_day_minutes       integer      not null default 240,
    created_at             timestamptz  not null default now()
);

create table users (
    id            uuid primary key,
    email         varchar(255) not null,
    password_hash varchar(255) not null,
    created_at    timestamptz  not null default now()
);
create unique index uk_users_email on users (lower(email));

-- ---------- Org structure ----------
create table departments (
    id               uuid primary key,
    organization_id  uuid not null references organizations (id),
    name             varchar(120) not null,
    code             varchar(20),
    parent_id        uuid references departments (id),
    head_employee_id uuid,
    created_at       timestamptz not null default now(),
    constraint uk_departments_name unique (organization_id, name)
);

create table positions (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    title           varchar(120) not null,
    department_id   uuid references departments (id),
    grade           varchar(40),
    created_at      timestamptz not null default now()
);

create table locations (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    name            varchar(120) not null,
    address         varchar(255),
    created_at      timestamptz not null default now()
);

create table holidays (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    date            date not null,
    name            varchar(120) not null,
    created_at      timestamptz not null default now(),
    constraint uk_holidays_date unique (organization_id, date)
);

-- ---------- People ----------
create table employees (
    id               uuid primary key,
    organization_id  uuid not null references organizations (id),
    employee_number  varchar(20)  not null,
    first_name       varchar(80)  not null,
    middle_name      varchar(80),
    last_name        varchar(80)  not null,
    preferred_name   varchar(80),
    work_email       varchar(255) not null,
    personal_email   varchar(255),
    phone            varchar(12) check (phone ~ '^254[17][0-9]{8}$'),
    gender           varchar(20),
    date_of_birth    date,
    nationality      varchar(60),
    department_id    uuid references departments (id),
    position_id      uuid references positions (id),
    manager_id       uuid references employees (id),
    location_id      uuid references locations (id),
    status           varchar(20)  not null,
    start_date       date         not null,
    last_working_day date,
    show_birthday    boolean      not null default true,
    bio              varchar(2000),
    deleted_at       timestamptz,
    created_at       timestamptz  not null default now(),
    updated_at       timestamptz  not null default now(),
    version          integer      not null default 0,
    constraint uk_employees_number unique (organization_id, employee_number)
);
create unique index uk_employees_work_email on employees (organization_id, lower(work_email));
create index ix_employees_manager on employees (organization_id, manager_id);
create index ix_employees_department on employees (organization_id, department_id);

alter table departments add constraint fk_departments_head foreign key (head_employee_id) references employees (id);

create table memberships (
    id              uuid primary key,
    user_id         uuid not null references users (id),
    organization_id uuid not null references organizations (id),
    employee_id     uuid references employees (id),
    roles           text[] not null,
    active          boolean not null default true,
    created_at      timestamptz not null default now(),
    constraint uk_memberships_user_org unique (user_id, organization_id)
);

create table emergency_contacts (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    employee_id     uuid not null references employees (id),
    name            varchar(120) not null,
    relationship    varchar(60)  not null,
    phone           varchar(12)  not null check (phone ~ '^254[17][0-9]{8}$'),
    alt_phone       varchar(12) check (alt_phone ~ '^254[17][0-9]{8}$'),
    is_primary      boolean not null default false,
    created_at      timestamptz not null default now()
);
create index ix_emergency_contacts_employee on emergency_contacts (organization_id, employee_id);

create table next_of_kin (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    employee_id     uuid not null references employees (id),
    name            varchar(120) not null,
    relationship    varchar(60)  not null,
    phone           varchar(12) check (phone ~ '^254[17][0-9]{8}$'),
    share_pct       numeric(5, 2) not null check (share_pct > 0 and share_pct <= 100),
    created_at      timestamptz not null default now()
);
create index ix_next_of_kin_employee on next_of_kin (organization_id, employee_id);

create table employment_status_history (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    employee_id     uuid not null references employees (id),
    from_status     varchar(20) not null,
    to_status       varchar(20) not null,
    effective_date  date not null,
    reason          varchar(500),
    actor_id        uuid not null,
    created_at      timestamptz not null default now()
);
create index ix_status_history_employee on employment_status_history (organization_id, employee_id);

-- ---------- Leave ----------
create table leave_types (
    id                     uuid primary key,
    organization_id        uuid not null references organizations (id),
    name                   varchar(80) not null,
    code                   varchar(20) not null,
    color                  varchar(9),
    paid_pct               integer not null default 100 check (paid_pct between 0 and 100),
    monthly_accrual        numeric(5, 2),
    yearly_grant           numeric(5, 2),
    unlimited              boolean not null default false,
    counts_weekends        boolean not null default false,
    counts_holidays        boolean not null default false,
    allow_negative         boolean not null default false,
    max_negative           numeric(5, 2) not null default 0,
    allow_during_probation boolean not null default true,
    min_notice_days        integer not null default 0,
    approval_chain         varchar(20) not null default 'MANAGER_HR',
    active                 boolean not null default true,
    created_at             timestamptz not null default now(),
    constraint uk_leave_types_code unique (organization_id, code)
);

create table leave_requests (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    employee_id     uuid not null references employees (id),
    leave_type_id   uuid not null references leave_types (id),
    start_date      date not null,
    end_date        date not null,
    start_half      boolean not null default false,
    end_half        boolean not null default false,
    days            numeric(6, 2) not null,
    reason          varchar(1000),
    reliever_id     uuid references employees (id),
    handover        varchar(2000),
    status          varchar(20) not null,
    chain           varchar(40) not null, -- approval steps copied at submit (LV-14), e.g. 'MANAGER,HR'
    current_step    varchar(20),
    decided_at      timestamptz,
    created_at      timestamptz not null default now(),
    version         integer not null default 0,
    check (end_date >= start_date)
);
create index ix_leave_requests_employee on leave_requests (organization_id, employee_id, status);

create table leave_approvals (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    request_id      uuid not null references leave_requests (id),
    step            varchar(20) not null,
    approver_id     uuid not null references employees (id),
    decision        varchar(20) not null,
    comment         varchar(1000),
    decided_at      timestamptz not null default now()
);
create index ix_leave_approvals_request on leave_approvals (organization_id, request_id);

-- Append-only. A balance is never stored: it is the sum of these rows.
create table leave_ledger (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    employee_id     uuid not null references employees (id),
    leave_type_id   uuid not null references leave_types (id),
    entry_type      varchar(20) not null,
    days            numeric(6, 2) not null,
    period          varchar(7) not null,
    request_id      uuid references leave_requests (id),
    reason          varchar(500),
    actor_id        uuid,
    created_at      timestamptz not null default now()
);
create index ix_leave_ledger_employee on leave_ledger (organization_id, employee_id, leave_type_id);
-- LV-03: running the accrual job twice adds nothing.
create unique index uk_leave_ledger_accrual on leave_ledger (employee_id, leave_type_id, period, entry_type)
    where entry_type in ('ACCRUAL', 'GRANT');

-- ---------- Attendance ----------
create table attendance_punches (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    employee_id     uuid not null references employees (id),
    ts              timestamptz not null,
    direction       varchar(5) not null check (direction in ('IN', 'OUT')),
    source          varchar(20) not null,
    ip              varchar(45),
    lat             numeric(9, 6),
    lng             numeric(9, 6),
    created_at      timestamptz not null default now()
);
create index ix_punches_employee_ts on attendance_punches (organization_id, employee_id, ts);

create table absence_notices (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    employee_id     uuid not null references employees (id),
    date            date not null,
    reason          varchar(20) not null,
    note            varchar(1000),
    submitted_at    timestamptz not null,
    submitted_by    uuid not null,
    created_at      timestamptz not null default now(),
    constraint uk_absence_notices_day unique (employee_id, date)
);

create table attendance_periods (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    period          varchar(7) not null,
    closed_at       timestamptz not null,
    closed_by       uuid not null,
    constraint uk_attendance_periods unique (organization_id, period)
);

create table attendance_months (
    id                 uuid primary key,
    organization_id    uuid not null references organizations (id),
    employee_id        uuid not null references employees (id),
    period             varchar(7) not null,
    expected_days      numeric(4, 1) not null,
    present_days       numeric(4, 1) not null,
    absent_with_notice integer not null,
    absent_no_notice   integer not null,
    late_days          integer not null,
    attendance_pct     numeric(5, 1),
    created_at         timestamptz not null default now(),
    constraint uk_attendance_months unique (employee_id, period)
);

-- ---------- Audit ----------
create table audit_logs (
    id              uuid primary key,
    organization_id uuid not null references organizations (id),
    actor_id        uuid,
    action          varchar(60) not null,
    resource_type   varchar(40) not null,
    resource_id     uuid,
    detail          varchar(2000),
    created_at      timestamptz not null default now()
);
create index ix_audit_logs_resource on audit_logs (organization_id, resource_type, resource_id);
create index ix_audit_logs_created on audit_logs (organization_id, created_at desc);
