# Fuel Log — Design

**Date:** 2026-12-03
**Author:** Hermes (with Derek)
**Status:** SUPERSEDED — see `2026-12-03-fuel-log-design-local.md` (local single-user build with mileage)

## Intent

A small business runs up to ~24 drivers, each fueling a truck at most once a day. Each
driver needs to record **which truck** and **how many gallons** — the date and time are
captured automatically — and the owner needs to pull **weekly and monthly reports** of fuel
used per truck (and per driver).

The log entry itself is a 10-second task on a phone at the pump. The reporting is the point
of the product: it exists so that at the end of a week or month there is an accurate,
unsplit total per truck.

## Who uses it

- **Driver** — logs in on their phone, saves a fill with two inputs, sees their own recent
  entries, can fix a mistake made that same day, can change their own password.
- **Admin (Derek)** — creates and manages driver accounts, maintains the truck list, sees
  every entry, pulls and exports reports.

## Goals

- One-screen, mobile-first logging: live date/time, truck dropdown, gallons, Save.
- Timestamps are server-side and trustworthy; display is local (`America/Indiana/Indianapolis`).
- Reports: pick a range → totals per truck (gallons, fill count, average) with driver and
  day breakdowns, CSV download, print-friendly view.
- Always available, no maintenance, free at this volume.
- Data is never trapped: CSV export in-app, plus a weekly database export to the NAS.

## Non-goals

- Offline logging queue (a failed save shows a clear error and keeps the typed values).
- Any fields beyond the two asked for: no odometer, DEF, price/gallon, state, receipt photo,
  IFTA tax math.
- Self-service signup, email-based password reset, SSO, MFA.
- Native app-store builds. Mobile web / installable PWA only.
- Integrations with fuel cards or accounting.

## Anti-goals (this would be a failure even if it technically works)

- One truck's totals split across two rows because someone typed `117` and someone typed
  `T117`. → truck number is a managed dropdown, never free text.
- Drivers stop using it because logging is slow or fussy.
- A save that silently disappears.

## Constraints

- ≤24 users, ≤1 write/day each: load is negligible; request volume is nowhere near any limit.
- CPU is the real limit, not requests: Workers Free allows **10 ms CPU/request**, and password
  hashing alone exceeds it. So the plan choice is a design input, not a footnote (see Billing).
- Must work when PC1 is asleep or rebooting → **not** hosted on the home rig.
- Domain: `fuel.trihardgaming.com` (zone already owned and managed in Cloudflare).
- No email provider may be required anywhere in the flow.

## Approaches considered

**A. Cloudflare Worker + D1 + static assets — chosen.**
One Worker serves the API and the frontend; D1 (SQLite) holds the data. Same vendor that
already owns the domain and the tunnel, always on, nothing to patch or maintain, no idle
pause, and the auth surface is small enough to own outright (~80 lines).

**B. Supabase + static frontend.** Turnkey auth and a SQL console, less code from me. Rejected:
a second vendor, free projects pause after a week of inactivity, and its user model is
email-shaped — we'd still bolt on a username path, so the "less code" saving shrinks.

**C. Home rig behind the existing Cloudflare tunnel** (the WatchParty pattern). Rejected:
free and fully controlled, but no logging whenever PC1 is off, which contradicts
"accessible anywhere".

## Design

### Stack

- One Cloudflare Worker in TypeScript, serving `/api/*` and the static frontend through
  Workers Static Assets.
- D1 (SQLite) for storage, schema in `migrations/0001_init.sql`, applied with
  `wrangler d1 migrations apply`.
- Frontend: plain ES modules + plain CSS, no framework and no build step. The app is a
  handful of screens; a framework would be overhead and would obscure the logic.
- `wrangler` for deploy, route bound to `fuel.trihardgaming.com` in `wrangler.toml`.

### Data model

```sql
users(id, username UNIQUE, display_name, role TEXT CHECK(role IN ('admin','driver')),
      pw_hash, pw_salt, pw_iter INTEGER, is_active INTEGER, created_at)
sessions(id, user_id, created_at, expires_at, ip, user_agent)
trucks(id, number UNIQUE, label, is_active INTEGER, sort_order INTEGER)
entries(id, user_id, truck_id, truck_number, gallons REAL,
        logged_at, created_at, updated_at, edited_by, note, deleted_at)
login_attempts(username, ip, ts)
audit_log(id, actor_user_id, action, target, detail, ts)
```

`entries.truck_number` is a **snapshot** of the truck number at save time, so renaming a
truck never rewrites history. Trucks are deactivated, never deleted, so report grouping by
`truck_id` stays clean.

Deletes are **soft** (`deleted_at`): reports and list views exclude them, the 30-second Undo
clears the flag, and the admin can restore a deleted fill later. Nothing is ever destroyed
except by the weekly export-and-prune policy, which does not exist.

### Business rules (settled during review)

- **More than one fill per truck per day is allowed** — trucks do get fueled twice, and two
  drivers can share a truck across shifts. No unique index. Instead: before saving, if that
  truck already has a fill today, the app shows who logged it, at what time, and how many
  gallons, and asks the driver to confirm. Prevent silent double-counting without blocking
  a legitimate second fill.
- **Backdating is an admin action.** A driver can only save "now" and can only correct an
  entry from that same day. The admin can create an entry on behalf of any driver with an
  explicit date/time (phone died, fill happened last night at 23:40), and can change
  `logged_at` on any entry. Both are written to `audit_log`.
- Gallons: greater than 0, at most two decimals, sanity ceiling of 500 gal per fill (warning,
  not a hard block) — a mistyped `1486` should be caught, not silently accepted.

### Auth

- Username + password. **workerd hard-caps PBKDF2 at 100,000 iterations**
  (`DEFAULT_MAX_PBKDF2_ITERATIONS`), so the originally planned 210k is impossible. Either:
  argon2id via `hash-wasm` (m = 19 MiB, t = 2, p = 1 — comfortable under the Paid plan's CPU
  budget), or PBKDF2-SHA256 pinned at the 100,000 cap, which is well under OWASP's 600k and
  only defensible alongside admin-set long passwords and login throttling. **Open decision:
  it follows the plan choice (see Billing).** 16-byte random salt in both cases, constant-time
  comparison.
- Sessions: opaque 32-byte random token in an `HttpOnly; Secure; SameSite=Lax` cookie,
  30-day expiry, sliding refresh on use, row-backed so logout/deactivation revokes instantly.
- Throttling: 5 failed logins per username per 15 minutes → 429 with a retry hint; a per-IP
  cap on top.
- Accounts are created by the admin, who sets the initial password and hands it over. Drivers
  change their own password in the app. Admin can reset any password. No email anywhere.
- CSRF: `SameSite=Lax` plus an Origin check on every non-GET request.

### API

```
POST   /api/login                 {username, password}
POST   /api/logout
GET    /api/me
POST   /api/me/password           {current, next}

GET    /api/entries?from&to&scope=mine|all
POST   /api/entries               {truck_id, gallons}   → server timestamps
PATCH  /api/entries/:id           {truck_id?, gallons?, note?, logged_at?}
DELETE /api/entries/:id           → soft delete; Undo restores
POST   /api/entries/restore/:id   → admin or the owner, within the undo window any time

GET    /api/reports/summary?from&to&group=truck|driver|day
GET    /api/reports/export.csv?from&to

# admin only
GET|POST|PATCH  /api/users, POST /api/users/:id/password
GET|POST|PATCH  /api/trucks
POST   /api/entries/on-behalf     {user_id, truck_id, gallons, logged_at}
```

JSON in and out; errors are `{error:{code,message}}` with correct status codes.

Permissions: a driver reads and writes only their own entries and may edit or delete only
entries from the current local day. Admin may do anything.

### Screens

1. **Log** (default for everyone) — large live date/time header; truck dropdown (remembers the
   user's last truck); gallons numeric input with a decimal keypad; Save. After saving, a
   confirmation card with a 30-second Undo. Below: the user's own entries this week.
2. **My history** — range filter, edit/delete own same-day entries, change password.
3. **Reports** (admin) — from/to pickers defaulting to this week or this month, tabs for
   Truck / Driver / Day, columns for gallons, fills, average, plus CSV and Print buttons.
4. **Admin** — users (add, reset password, deactivate) and trucks (add, rename, reorder,
   deactivate).

Mobile-first, content column ~520 px, fine on desktop. PWA manifest and icons; the service
worker caches the app shell only.

### Reporting semantics

- Period boundaries are computed in `America/Indiana/Indianapolis` (DST handled by `Intl`),
  then converted to UTC to query `entries.logged_at`.
- Defaults: week = Monday–Sunday of the current week; month = 1st through today. Arbitrary
  ranges allowed.
- CSV columns: `date, time, truck, driver, gallons, entry_id`, stable ordering.

### Billing decision (this is what blocks the auth module)

| Option | Cost | Auth strength | Catch |
|---|---|---|---|
| **Workers Paid** (recommended) | **$5/mo** | argon2id via hash-wasm — a proper KDF | None worth mentioning at this scale; 30 s CPU default and request headroom for years |
| Workers Free | $0 | PBKDF2-SHA256 at the platform's 100,000 cap — below OWASP's 600k — plus throttling and long admin-set passwords | The hash alone sits at the 10 ms CPU ceiling, so a login can intermittently fail with error 1102 |
| Free + Cloudflare Access in front | $0 | Strongest door overall | An emailed one-time code before the app's own login; friction at every login, and every driver needs an email address |

Everything else in this document is independent of this choice.

### Operations

- Deploy: `npx wrangler d1 migrations apply` then `npx wrangler deploy`.
- Seed: `npm run seed:admin` inserts the first admin account (prompts for username/password).
- Backup: weekly `wrangler d1 export` → gzip → `\\192.168.50.28\DerekPCBackup\fuel-log\`
  (keep 12), driven by a Hermes cron job. CSV export is always available in-app regardless.
- Observability: `wrangler tail`; `audit_log` records account changes, password resets and
  entry edits by admins.

### Testing

- Unit (`node:test`): password hash/verify, token generation, report aggregation, local-day
  boundary math including a DST change, CSV serialization.
- Integration (`vitest` with `@cloudflare/vitest-pool-workers` against local D1): login →
  save entry → range query; permission checks (driver cannot read another driver's entries,
  cannot edit an older entry; admin can).
- Manual smoke from a phone against the deployed URL before handing out credentials.

### What's left to the builder

- Visual styling, icon set, microcopy.
- Whether a 12-month trend chart joins the Reports screen (only if it costs little).
- Query/index tuning — none is expected to be needed at this volume.
