-- Gives an employee who is already in the portal a login with a temporary password.
-- Add the employee in the portal first (their work email must match).
--
-- Run on the server:
--   read -s -p "Temporary password: " P; echo
--   sudo -u postgres psql -d ndai_staff -v email=jane@ndai.africa -v password="$P" < create-login.sql
--
-- Optional: -v role=MANAGER or -v role=FINANCE (default: an ordinary employee login).
-- Safe to run again: it stops if the person already has a login.

\set ON_ERROR_STOP on
\if :{?role}
\else
  \set role EMPLOYEE
\endif

select :'role' in ('EMPLOYEE', 'MANAGER', 'FINANCE') as role_ok, length(:'password') >= 10 as pw_ok \gset
\if :role_ok
\else
  \echo 'role must be EMPLOYEE, MANAGER or FINANCE. Nothing changed.'
  \quit
\endif
\if :pw_ok
\else
  \echo 'The password must be at least 10 characters. Nothing changed.'
  \quit
\endif

select count(*) = 0 as none, count(*) > 1 as many from employees
 where lower(work_email) = lower(:'email') and deleted_at is null and status <> 'EXITED' \gset
\if :none
  \echo 'No current employee has the work email' :email '- add them in the portal first. Nothing changed.'
  \quit
\endif
\if :many
  \echo 'More than one organization has an employee with' :email '- nothing changed.'
  \quit
\endif

select id as emp, organization_id as org from employees
 where lower(work_email) = lower(:'email') and deleted_at is null and status <> 'EXITED' \gset

select exists (select 1 from memberships where employee_id = :'emp') as has_login \gset
\if :has_login
  \echo :email 'already has a login. Nothing changed.'
  \quit
\endif

create extension if not exists pgcrypto;

begin;
-- A person who already has a login elsewhere keeps their own password.
insert into users (id, email, password_hash)
values (gen_random_uuid(), lower(:'email'), crypt(:'password', gen_salt('bf', 12)))
on conflict (lower(email)) do nothing;

insert into memberships (id, user_id, organization_id, employee_id, roles)
select gen_random_uuid(), u.id, :'org', :'emp', array(select distinct unnest(array['EMPLOYEE', :'role']))
  from users u where lower(u.email) = lower(:'email');
commit;

\echo 'Done:' :email 'can now log in with the temporary password.'
