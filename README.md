# Ndai Staff Portal API

Spring Boot 4 / Java 21 / PostgreSQL REST API for the Ndai staff portal.
Built from *Staff Management Platform — Build Spec* and *backend-api-requirements.md* (1 Dec 2026).

## Run it

1. Create a database: `create database ndai_staff;`
2. `cp .env.example .env` and fill it in. `JWT_SECRET` needs 32+ characters, and `DATA_ENCRYPTION_KEY` is `openssl rand -base64 32`.
3. Start it:

   ```powershell
   $env:SPRING_PROFILES_ACTIVE="local"; .\mvnw.cmd spring-boot:run
   ```

Flyway creates the schema on first start.

- **Swagger UI:** http://localhost:8080/swagger-ui.html
- **OpenAPI JSON**, for `openapi-typescript`: http://localhost:8080/v3/api-docs

Production (`prod` profile) hides Swagger unless `API_DOCS_ENABLED=true`.

Tests: `.\mvnw.cmd test` runs the business-rule unit tests: leave, attendance, review scoring, status transitions and TOTP.

## First Org Admin and HR logins

`scripts/seed-accounts.sql` is plain SQL; run it with `psql` after the API has started once (so the tables exist):

```bash
read -s -p "Admin password: " A; echo; read -s -p "HR password: " H; echo
sudo -u postgres psql -d ndai_staff -v admin_email=admin@ndai.africa -v hr_email=hr@ndai.africa -v admin_pw="$A" -v hr_pw="$H" < scripts/seed-accounts.sql
```

- **What it creates:** the "Ndai" organization, an Org Admin, an HR login in Human Resources, the Kenya leave types, the default checklists and the Tech review template.
- **Rerunning:** it stops if the organization already exists, so a second run changes nothing.
- **Passwords:** 10+ characters each.
- **First sign-in:** each person sets up an authenticator app.

## Giving an employee a login (until the web app has the button)

`scripts/create-login.sql` gives an employee who is already in the portal a login with a temporary password:

```bash
read -s -p "Temporary password: " P; echo
sudo -u postgres psql -d ndai_staff -v email=jane@ndai.africa -v password="$P" < scripts/create-login.sql
```

- **Roles:** add `-v role=MANAGER` or `-v role=FINANCE` for those roles.
- **Rerunning:** it stops if the person already has a login.
- **For the web app:** the same thing is the API call `POST /api/v1/members { employeeId, password, roles }`.

## Signing in (what the web app does)

1. `POST /auth/signup` or `POST /auth/login`. The response is one of:
   - a session: `accessToken`, plus an httpOnly refresh cookie;
   - a 2FA challenge (`challengeToken`): send it to `POST /auth/2fa/verify` with a `code` or a `recoveryCode`;
   - a required 2FA setup (`setupToken`): call `POST /auth/2fa/setup`, then `POST /auth/2fa/enable`. Org Admin and HR always land here until they enable 2FA;
   - a list of `orgs`: log in again with `orgSlug`.
2. Access tokens last 15 minutes. `POST /auth/refresh` with header `X-CSRF: 1` rotates the cookie and returns a new token. Reusing an old refresh token ends that session.
3. Until the user acknowledges the privacy notice (`GET /privacy-notices/current`, then `POST /me/privacy-notice/acknowledge`), other endpoints return `PRIVACY_NOTICE_REQUIRED`.
4. Staff join through `POST /members/invite`, which emails a link and also returns it. They accept with `POST /auth/accept-invite`. `GET /members/invites` lists invites not accepted yet (`PENDING` or `EXPIRED`). To resend, call `POST /members/invite` again: it cancels the old link and returns a new one.
5. Device collectors send `X-Api-Key: nsk_...` to `POST /attendance/punches/bulk`. Create keys at `/api-keys`.

In Swagger, the first admin needs an authenticator app (Google Authenticator or similar) to finish signup. For local clicking-around only, you can set `REQUIRE_ADMIN_2FA=false`.

## Conventions

- **Paths and formats:** everything is under `/api/v1`. JSON is camelCase, dates are `YYYY-MM-DD`, periods are `YYYY-MM`, money is in KES.
- **Errors:** `application/problem+json` with a stable `code`, for example `LEAVE_OVERLAP`, `SELF_ACTION_FORBIDDEN`, `TEMPLATE_INVALID`, `MONTH_CLOSED`, `ASSETS_OUTSTANDING` or `PRIVACY_NOTICE_REQUIRED`. Validation errors add `errors: { field: message }`.
- **Permissions:** records carry `permissions` (for example `canDecide`, `canSign`) so the UI doesn't re-implement rules.
- **Multi-tenant:** every tenant table has `organization_id`. Hibernate `@TenantId` scopes every query, and lookups by id are checked again. Another org's ids return 404.
- **Roles:** `ORG_ADMIN`, `HR`, `MANAGER`, `FINANCE` and `EMPLOYEE`. They're read from the database on every request.
- **Encryption:** statutory ids, payout details, 2FA secrets and profile change values are AES-256-GCM encrypted at rest. Responses mask them. `POST .../statutory/reveal` shows one value and is audited.
- **Email/SMS:** delivered from an outbox every 30 seconds, after the action commits. They go out only when SMTP or Africa's Talking is configured.

## Modules

| Area | What's there |
|---|---|
| Auth | signup, login, 2FA (TOTP plus recovery codes), refresh rotation with reuse detection, logout, sessions, org switching, invites, forgot/reset password, email verification, lockout, rate limits, privacy notice |
| Org | settings, departments, positions, locations (geofence and IP allowlist), holidays (Kenya seed, movable ones confirmed by HR), work schedules per person by date, API keys, notification channels, email templates |
| People | employees, directory, org chart, summary with completeness, photo, status transitions, contracts and probation (recommend, confirm, extend), exit with leave payout, emergency contacts, next of kin, statutory ids (encrypted, reveal), profile change requests |
| Documents | uploads (type checked from the content), versions, confidential flag, required documents per contract type, missing and expiring lists, generated PDFs |
| Leave | ledger balances, preview, drafts, manager→HR approval with routing (delegations; manager away goes to their manager), recall, cancel, adjustments, team-clash warning, calendar, iCal feed, monthly accrual and yearly grants, year-end carry-forward and expiry, holiday recounts |
| Attendance | clock in/out with geofence/IP checks, device bulk punches, CSV import, daily status, remote work, absence notices (reclassify, convert to leave), corrections (Admin-only in closed months), month grid, exceptions, month close and reopen |
| Reviews | versioned templates (validated), cycles, scoring computed on the server, self-assessment, submit → calibrate → share → acknowledge/dispute → sign → close, Excel scoresheet import (preview, fix matches, commit) and template download, PDF, payroll gate |
| Discipline | PIPs (goals, check-ins, extend, close) and warnings (draft, issue with letter PDF, acknowledge, withdraw, expire). Drafts come from review bands and flags |
| Policies | policies and SOPs, versions with diff, publish (material or minor), acknowledgements, reminders, search |
| Lifecycle | onboarding/offboarding checklist templates; the default onboarding checklist starts automatically for new hires; assets with assignment history and clearance checks |
| Company | announcements (audience, require read), company events, layered calendar, birthdays and anniversaries, people search |
| Inbox | tasks (shared HR tasks complete for everyone), notifications, preferences |
| Reports | role-shaped dashboard, analytics, 8 reports in JSON or CSV |
| Privacy | my data export, who viewed my sensitive details, anonymize after retention, breach log, audit log |
| Careers | job posts (draft → approval → publish → pause/close), versioned apply forms with knockout and scoring questions, question bank, skills dictionary, pipeline stages, applicants with a match score and breakdown, notes, bulk actions, CSV export, interviews (.ics) and scorecards, offers with PDF letter and accept/decline link, convert to employee, talent pool, referrals, internal job board, reports, website webhooks |
| Careers (public, no login) | `/public/v1`: org profile, job list/detail (cached, ETag, `jsonLd`), `jobs.json`, `jobs.rss`, apply form, uploads, submit, status/withdraw/delete-request/CV update by token, interview .ics, offer view/letter/decision by token, custom-domain lookup, talent-pool renewal |
| Jobs | accrual, year end, probation, contract and document reminders, birthdays, review/PIP/policy reminders, missing clock-out, absence threshold, stale approvals |

## Simplifications (known limits)

Search the code for `SPEC-ASSUMPTION` and `ponytail:` for the details.

- **Auth:**
  - Passwords use BCrypt, not argon2. There's no breached-password check.
  - Platform Admin impersonation (AU-12) isn't built.
  - Rate limits and 2FA attempt counters are in memory, so they're per instance.
- **Files:** stored on local disk (`STORAGE_DIR`) and streamed to signed-in users. There are no S3 signed URLs and no virus scan.
- **Leave:**
  - Leave types are org-wide; there are no per-contract leave policies.
  - Sick leave is one 14-day pool, without the pay tiers.
  - Not built: days off in lieu, exact pro-rata accrual, and a locked probation bucket.
- **Status changes:** applied when made, even with a future effective date.
- **Careers:**
  - Virus scan (ClamAV) and captcha (Cloudflare Turnstile) run only when `CLAMAV_HOST` and `TURNSTILE_SECRET` are set.
  - CVs are PDF or DOCX. There's no OCR for scanned CVs (they score on answers only) and no old `.doc` files.
  - A custom apply domain must also be added to `CORS_ORIGINS`.
  - Not built: "save as template" (duplicate a job instead), hiring-manager stage proposals, daily digests.
  - Candidate links in emails point at the web app: `/careers/status/{token}`, `/offer/{token}`, `/careers/renew/{token}`.
- **Jobs:** run on one schedule in Nairobi time. There's no per-org timezone dispatcher, job history table or daily digest. Orphan files and old GPS points aren't purged.
- **Concurrency:** there's no `Idempotency-Key` support, and `If-Match` versioning exists only on employee updates.
- **Exports:** the data export is a synchronous JSON download, not a zip produced by a background job.
- **Search:** uses `ILIKE`, not Postgres full-text search.
