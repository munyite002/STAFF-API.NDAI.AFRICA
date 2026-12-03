-- Creates the Ndai organization with its first Org Admin and HR logins, the Kenya leave types,
-- the onboarding/offboarding checklists and the Tech review template. Plain SQL: no app, no server.
--
-- Run on the server (the API must have started once, so the tables exist):
--   read -s -p "Admin password: " A; echo; read -s -p "HR password: " H; echo
--   sudo -u postgres psql -d ndai_staff -v admin_email=admin@ndai.africa -v hr_email=hr@ndai.africa \
--        -v admin_pw="$A" -v hr_pw="$H" < seed-accounts.sql
--
-- Safe to run again: it stops if the organization already exists. Passwords need 10+ characters.
-- Both people are asked to set up an authenticator app at first sign-in.

\set ON_ERROR_STOP on
\set org_name 'Ndai'
\set org_slug 'ndai'

select exists (select 1 from organizations where slug = :'org_slug') as already \gset
\if :already
  \echo 'Organization' :org_slug 'already exists. Nothing changed.'
  \quit
\endif

select length(:'admin_pw') >= 10 and length(:'hr_pw') >= 10 as pw_ok \gset
\if :pw_ok
\else
  \echo 'Passwords must be at least 10 characters. Nothing changed.'
  \quit
\endif

create extension if not exists pgcrypto;

select gen_random_uuid() as org, gen_random_uuid() as admin_user, gen_random_uuid() as hr_user,
       gen_random_uuid() as admin_emp, gen_random_uuid() as hr_emp, gen_random_uuid() as hr_dept,
       (now() at time zone 'Africa/Nairobi')::date as today \gset

begin;

insert into organizations (id, name, slug, employee_counter) values (:'org', :'org_name', :'org_slug', 2);

-- BCrypt hashes ($2a$, cost 12), the same format the API checks.
insert into users (id, email, password_hash, email_verified_at) values
  (:'admin_user', lower(:'admin_email'), crypt(:'admin_pw', gen_salt('bf', 12)), now()),
  (:'hr_user',    lower(:'hr_email'),    crypt(:'hr_pw',    gen_salt('bf', 12)), now());

insert into departments (id, organization_id, name, code) values (:'hr_dept', :'org', 'Human Resources', 'HR');

insert into employees (id, organization_id, employee_number, first_name, last_name, work_email, status, start_date, department_id) values
  (:'admin_emp', :'org', 'EMP-0001', 'Ndai', 'Admin', lower(:'admin_email'), 'ACTIVE', :'today', null),
  (:'hr_emp',    :'org', 'EMP-0002', 'Ndai', 'HR',    lower(:'hr_email'),    'ACTIVE', :'today', :'hr_dept');

insert into memberships (id, user_id, organization_id, employee_id, roles) values
  (gen_random_uuid(), :'admin_user', :'org', :'admin_emp', array['EMPLOYEE', 'ORG_ADMIN']),
  (gen_random_uuid(), :'hr_user',    :'org', :'hr_emp',    array['EMPLOYEE', 'HR']);

-- Kenya leave types (editable later in Settings).
insert into leave_types (id, organization_id, name, code, color, paid_pct, monthly_accrual, yearly_grant, unlimited,
                         counts_weekends, counts_holidays, min_notice_days, allow_during_probation, approval_chain) values
  (gen_random_uuid(), :'org', 'Annual leave',        'ANNUAL',        '#2563eb', 100, 1.75, null, false, false, false, 0, false, 'MANAGER_HR'),
  (gen_random_uuid(), :'org', 'Sick leave',          'SICK',          '#dc2626', 100, null, 14,   false, false, false, 0, true,  'MANAGER_HR'),
  (gen_random_uuid(), :'org', 'Maternity leave',     'MATERNITY',     '#db2777', 100, null, null, true,  true,  true,  7, true,  'MANAGER_HR'),
  (gen_random_uuid(), :'org', 'Paternity leave',     'PATERNITY',     '#7c3aed', 100, null, null, true,  true,  true,  0, true,  'MANAGER_HR'),
  (gen_random_uuid(), :'org', 'Compassionate leave', 'COMPASSIONATE', '#0d9488', 100, null, 5,    false, false, false, 0, true,  'MANAGER_HR'),
  (gen_random_uuid(), :'org', 'Unpaid leave',        'UNPAID',        '#6b7280', 0,   null, null, true,  false, false, 0, true,  'MANAGER_HR');

insert into checklist_templates (id, organization_id, kind, name, is_default, tasks) values
  (gen_random_uuid(), :'org', 'ONBOARDING', 'Standard onboarding', true, '[
    {"title":"Send offer letter","assigneeRole":"HR","dueOffsetDays":-7,"requiresDocument":false,"clearance":false,"autoPolicies":false},
    {"title":"Collect ID, KRA, NSSF and SHA numbers","assigneeRole":"HR","dueOffsetDays":-3,"requiresDocument":false,"clearance":false,"autoPolicies":false},
    {"title":"Sign contract","assigneeRole":"HR","dueOffsetDays":0,"requiresDocument":true,"clearance":false,"autoPolicies":false},
    {"title":"Create email and accounts","assigneeRole":"IT","dueOffsetDays":-1,"requiresDocument":false,"clearance":false,"autoPolicies":false},
    {"title":"Assign laptop","assigneeRole":"IT","dueOffsetDays":0,"requiresDocument":false,"clearance":false,"autoPolicies":false},
    {"title":"Acknowledge policies","assigneeRole":"EMPLOYEE","dueOffsetDays":7,"requiresDocument":false,"clearance":false,"autoPolicies":true},
    {"title":"Introduce a first-week buddy","assigneeRole":"MANAGER","dueOffsetDays":0,"requiresDocument":false,"clearance":false,"autoPolicies":false},
    {"title":"30-day check-in","assigneeRole":"MANAGER","dueOffsetDays":30,"requiresDocument":false,"clearance":false,"autoPolicies":false},
    {"title":"Probation review","assigneeRole":"MANAGER","dueOffsetDays":76,"requiresDocument":false,"clearance":false,"autoPolicies":false}]'),
  (gen_random_uuid(), :'org', 'OFFBOARDING', 'Standard offboarding', true, '[
    {"title":"Record resignation or termination letter","assigneeRole":"HR","dueOffsetDays":-30,"requiresDocument":true,"clearance":false,"autoPolicies":false},
    {"title":"Compute final leave balance for Finance","assigneeRole":"HR","dueOffsetDays":-7,"requiresDocument":false,"clearance":false,"autoPolicies":false},
    {"title":"Write handover notes","assigneeRole":"EMPLOYEE","dueOffsetDays":-5,"requiresDocument":false,"clearance":false,"autoPolicies":false},
    {"title":"Return company assets","assigneeRole":"EMPLOYEE","dueOffsetDays":-1,"requiresDocument":false,"clearance":false,"autoPolicies":false},
    {"title":"Revoke accounts and access","assigneeRole":"IT","dueOffsetDays":0,"requiresDocument":false,"clearance":false,"autoPolicies":false},
    {"title":"Exit interview","assigneeRole":"HR","dueOffsetDays":-2,"requiresDocument":false,"clearance":false,"autoPolicies":false},
    {"title":"Clearance sign-off","assigneeRole":"HR","dueOffsetDays":0,"requiresDocument":false,"clearance":true,"autoPolicies":false},
    {"title":"Issue certificate of service","assigneeRole":"HR","dueOffsetDays":1,"requiresDocument":false,"clearance":false,"autoPolicies":false}]');

-- Tech review template from the November scoresheet (weights total 100).
insert into review_templates (id, organization_id, family_id, version, name, definition) values
  (gen_random_uuid(), :'org', gen_random_uuid(), 1, 'Tech monthly review', '{
    "attendanceSource":"SYSTEM_WITH_OVERRIDE",
    "attendanceBands":{"pct":[{"min":0.95,"score":5},{"min":0.90,"score":4},{"min":0.85,"score":3},{"min":0.75,"score":2},{"min":0,"score":1}],
                       "noNotice":[{"max":0,"score":5},{"max":1,"score":4},{"max":2,"score":3},{"max":4,"score":2},{"max":999,"score":1}]},
    "criteria":[
      {"key":"attendance","label":"Attendance","weight":25,"type":"AUTO_ATTENDANCE","guidance":"95%+ of expected days present and no absences without notice"},
      {"key":"reliability","label":"Reliability & communication","weight":20,"type":"MANUAL","guidance":"Always gives notice in advance, quick to respond, gives updates without being chased"},
      {"key":"delivery","label":"Delivery","weight":20,"type":"MANUAL","guidance":"Met all deadlines on the last projects, finished tasks fully"},
      {"key":"code_quality","label":"Code quality","weight":10,"type":"MANUAL","guidance":"Clean, tested code; reviews others code well"},
      {"key":"initiative","label":"Initiative & learning","weight":15,"type":"MANUAL","guidance":"Finished a course, or delivered an internal tool, demo or merged PR during idle time"},
      {"key":"teamwork","label":"Teamwork","weight":10,"type":"MANUAL","guidance":"Helps others, shares knowledge, lifts the team"}],
    "bands":[
      {"min":0,"rating":"Unsatisfactory","outcome":"Written warning plus a 30-day improvement plan","actions":["WARNING","PIP_30"]},
      {"min":50,"rating":"Needs improvement","outcome":"30-day improvement plan with weekly check-ins","actions":["PIP_30"]},
      {"min":70,"rating":"Meets expectations","outcome":"Normal pay, with agreed actions for next period","actions":[]},
      {"min":85,"rating":"Exceeds expectations","outcome":"Written recognition; consider for lead roles","actions":["RECOGNITION"]}],
    "flags":[{"field":"absent_no_notice","op":">=","value":3,"label":"Written warning","action":"WARNING"}],
    "excel":{"sheet":"Scores","columns":{"employee":["Developer","Employee","Name","Staff"]}}}');

commit;

\echo 'Done: organization' :org_slug 'with' :admin_email '(Org Admin) and' :hr_email '(HR).'
