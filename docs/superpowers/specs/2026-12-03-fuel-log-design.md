# Fuel Log — Design

**Date:** 2026-12-03
**Author:** Hermes (with Derek)
**Status:** awaiting Derek's approval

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

- ≤24 users, ≤1 write/day each: load is negligible; free tiers are orders of magnitude above it.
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
        logged_at, created_at, updated_at, edited_by, note)
login_attempts(username, ip, ts)
audit_log(id, actor_user_id, action, target, detail, ts)
```

`entries.truck_number` is a **snapshot** of the truck number at save time, so renaming a
truck never rewrites history. Trucks are deactivated, never deleted, so report grouping by
`truck_id` stays clean.

### Auth

- Username + password. PBKDF2-SHA256, 210,000 iterations, 16-byte random salt, base64-encoded,
  constant-time comparison on verify.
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
PATCH  /api/entries/:id           {truck_id?, gallons?, note?}
DELETE /api/entries/:id

GET    /api/reports/summary?from&to&group=truck|driver|day
GET    /api/reports/export.csv?from&to

# admin only
GET|POST|PATCH  /api/users, POST /api/users/:id/password
GET|POST|PATCH  /api/trucks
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
