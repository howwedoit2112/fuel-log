# Fuel Log — Design (local, single user)

**Date:** 2026-12-03
**Author:** Hermes (with Derek)
**Status:** awaiting Derek's approval
**Supersedes:** `2026-12-03-fuel-log-design.md` (v1: Cloudflare Worker + D1, multi-driver).

## What changed and why

The ask moved to **Derek's own logging app, hosted at home, used by him over LAN/VPN**, built
out properly so a multi-driver version later is a small step rather than a rewrite. That
removes the entire Cloudflare cost/CPU problem, and adds a **third field: current truck
mileage**.

## Intent

A driver logs each fuel fill: which truck, how many gallons, and the odometer reading at the
pump. Date and time are captured automatically. The value is what comes out of those numbers:
**gallons per week/month, miles per gallon per truck, and a truck's fuel economy over time** —
the thing that catches a leak, a bad injector, a mistyped odometer, or a fuel-theft problem.

Entry is a 15-second job on a phone at the pump. Everything else is reading.

## Who uses it

- **Derek, today** — one login, full access.
- **Structure reserved for later** — the schema carries `users`, `entries.user_id` and a `role`
  column, so adding drivers (each seeing only their own entries) is a UI and permission change,
  not a migration.

## Goals

- **Log**: live date/time, truck select, gallons, **current mileage**, Save — with validation
  that helps (mileage must advance, gallons sanity-checked, duplicate fill warned).
- **Dashboard**: this week / this month / all-time — gallons, miles, MPG, fills per truck.
- **Reports**: any date range, grouped by truck or by day, with gallons, miles, MPG, fills;
  CSV download and a print-styled sheet.
- **Per-fill context**: every entry shows miles since that truck's previous fill and the MPG
  for that interval, so a bad fill is obvious the moment it is saved.
- **Trust the numbers**: server timestamps, soft deletes with Undo, an audit trail of edits, an
  automatic daily database copy.
- **Runs at home, needs nothing else**: no subscription, no external service, no UI build step.

## Non-goals

- Multi-user UI now (no signup, no account admin screens, no email anywhere).
- Offline queue: a failed save keeps the typed values and says so; it does not store-and-sync.
- Price per gallon, cost totals, receipts, DEF, state/IFTA tax math, trailer records.
- Native app-store builds; mobile web / installable PWA only.
- Access from outside the home network in v1 (the tunnel is a one-line toggle later — see Ops).

## Anti-goals (failure even if it works)

- A truck's totals split across two rows because of typed variants → managed truck list.
- An entry with lower mileage than the previous fill, saved silently → validation + confirm.
- Numbers that don't reconcile: report gallons must equal the sum of the fills shown.
- Anything that makes logging feel like paperwork.

## Constraints

- One user, a few writes a week: load is irrelevant; correctness and clarity are the whole game.
- Hosted on PC1 (`192.168.50.18`), port **9120** (verified free), Python 3.13 in a project-local
  `uv` venv — the same pattern WatchParty uses.
- Reachable on LAN and over the existing VPN from the road. If PC1 is off, the app is off; that
  is acceptable for a personal tool and stated plainly.
- Data lives in one SQLite file, backed up, never in a service Derek doesn't control.

## Approaches considered

**A. FastAPI + SQLite on PC1, plain-JS frontend — chosen.** Matches the rig's existing pattern;
`hashlib.scrypt` in the stdlib gives real password hashing with no CPU ceiling; one process,
one data file, trivial backup, no build step, no vendor.

**B. Cloudflare Worker + D1** (v1's choice). Rejected now: it exists to be reachable when PC1 is
off, which is no longer a requirement, and it costs $5/mo plus a vendor relationship for a
single-user tool.

**C. Local desktop app** (Tauri/Electron). Rejected: fills are logged on the phone, so a desktop
app makes the important case worse and adds a toolchain for no gain.

## Design

### Stack

- **Backend**: Python 3.13, FastAPI + uvicorn, stdlib `sqlite3`, `hashlib.scrypt` for passwords,
  `zoneinfo` for local time. No ORM — the queries are few, and hand-written SQL is easier to
  read and verify.
- **Frontend**: one `index.html`, one stylesheet, ES-module JS, **no framework and no build
  step**. Charts are hand-drawn SVG (sparkline and bars) — no CDN, no dependency.
- **Storage**: `data/fuel.db`, WAL mode, foreign keys on.
- **Run**: `run.bat` → venv python → uvicorn on `0.0.0.0:9120`.

### Data model

```sql
users(id, username UNIQUE, display_name, role TEXT DEFAULT 'owner',   -- 'owner' | 'driver'
      pw_hash, pw_salt, pw_n INTEGER, pw_r INTEGER, pw_p INTEGER,
      is_active INTEGER DEFAULT 1, created_at)

sessions(id, user_id, created_at, expires_at, ip, user_agent)

trucks(id, number TEXT UNIQUE, label, is_active INTEGER DEFAULT 1, sort_order INTEGER)

entries(id, user_id, truck_id, truck_number,      -- snapshot at save time
        gallons REAL NOT NULL,
        mileage INTEGER NOT NULL,                  -- odometer miles at the pump
        note TEXT,
        logged_at TEXT NOT NULL,                   -- UTC ISO-8601
        created_at, updated_at, edited_by,
        deleted_at)                                -- soft delete

audit_log(id, actor_user_id, action, target, detail, ts)

login_attempts(username, ip, ts)
```

Indexes: `entries(truck_id, logged_at)`, `entries(logged_at)`, `sessions(expires_at)`.

`truck_number` is snapshotted so renaming a truck never rewrites history; reports group by
`truck_id`, and trucks are deactivated, never deleted.

Deletes are **soft**: excluded from lists and reports, Undo clears the flag, and any deleted
entry can be restored from its detail view.

### Business rules

- **Mileage must advance.** On save, the new reading must exceed that truck's most recent
  reading. If it doesn't, the app shows the previous reading and asks to confirm (odometer
  replacement and typos are both real). The truck selector displays each truck's last mileage,
  so it is checkable before typing.
- **Gallons**: > 0, at most two decimals; above 500 gal triggers a confirm, not a block.
- **Mileage**: whole number > 0; a jump of more than 1,500 miles since that truck's last fill
  triggers a confirm.
- **Multiple fills per truck per day are allowed.** If the truck already has a fill today, the
  app shows it (time, gallons, mileage) and asks to confirm.
- **Double-tap guard**: same user + truck + gallons within 60 seconds returns the existing entry
  instead of creating a duplicate.
- **Edits are audited**; `logged_at` is editable (a fill at 23:40 entered at 00:10 lands on the
  right day), and the change is written to `audit_log`.

### Derived numbers (computed on read, never stored)

Per truck, ordered by mileage:

- `miles = mileage(n) − mileage(n−1)`
- `mpg = miles ÷ gallons(n)` — fill-to-full method. A truck's first fill has no MPG and shows
  `—` rather than a guess.
- Rolling median MPG per truck (last 10 fills); a fill more than 20% below that median is
  flagged as an outlier on the dashboard — the leak / bad-injector / typo detector.

### API

```
POST   /api/login                {username, password}      → session cookie
POST   /api/logout
GET    /api/me
POST   /api/me/password          {current, next}

GET    /api/entries?from&to&truck_id&limit&offset
POST   /api/entries              {truck_id, gallons, mileage, note?, logged_at?, confirm?}
GET    /api/entries/:id
PATCH  /api/entries/:id
DELETE /api/entries/:id          → soft delete
POST   /api/entries/:id/restore
GET    /api/entries/:id/context  → previous fill + resulting miles/MPG (validation preview)

GET    /api/trucks, POST /api/trucks, PATCH /api/trucks/:id
GET    /api/dashboard            → week/month/all-time cards, last fill per truck, outliers,
                                   MPG sparkline series per truck
GET    /api/reports/summary?from&to&group=truck|day
GET    /api/reports/export.csv?from&to
GET    /api/backup               → copies the DB now; lists existing copies
```

Validation failures return `422` with `{error:{code, message, detail}}`; a `confirm_required`
code is what the UI turns into a "Save anyway?" prompt.

### Screens

1. **Log** (home) — big live clock and date; truck select (shows that truck's last mileage and
   last fill); gallons; mileage; optional note; Save. Inline validation as fields fill. After
   save: a result card with miles driven and MPG for that interval, plus a 30-second Undo.
   Below: the last five fills as compact rows.
2. **History** — filterable table (truck, date range); each row shows gallons, mileage, miles,
   MPG; expanding a row allows edit or delete. A "Deleted" toggle lists soft-deleted rows with
   Restore.
3. **Dashboard** — three summary cards (this week, this month, all time: gallons, miles, MPG,
   fills), a per-truck table, an MPG sparkline per truck, outlier warnings.
4. **Reports** — from/to with Week / Month / Custom shortcuts; group by Truck or Day; table with
   a totals row; CSV download; Print (print stylesheet, not a PDF library).
5. **Settings** — trucks (add, rename, reorder, deactivate), change password, export everything
   (CSV + JSON), backup now, and where the database lives.

Mobile-first: single column, ≥52 px tap targets, numeric keypads on number inputs,
`max-width: 640px` on desktop. PWA manifest and icons; the service worker caches only the app
shell. Dark and light follow the system.

### Reporting semantics

- All period math in `America/Indiana/Indianapolis`, converted to UTC for querying, DST-correct
  via `zoneinfo`.
- Week = Monday–Sunday; month = calendar month; custom ranges allowed.
- Totals: gallons, fills, miles (sum of in-range mileage deltas), MPG (miles ÷ gallons where
  both are defined), gallons per fill.
- CSV columns: `date, time, truck, driver, gallons, mileage, miles, mpg, note, entry_id`.
- Print layout: truck table, totals row, generated-at stamp.

### Auth

- One account created at setup (`python -m app.seed`); more accounts are possible in the data
  model but there is no UI for them yet.
- `hashlib.scrypt` (N = 32768, r = 8, p = 1, 16-byte salt, 32-byte key), parameters stored per
  row so they can be raised later; constant-time compare with `hmac.compare_digest`.
- Sessions: 32-byte random token in an `HttpOnly; SameSite=Lax` cookie, 30 days, sliding,
  row-backed so logout revokes. `Secure` is set automatically when the request arrives over
  HTTPS (tunnel), omitted on plain LAN HTTP so the cookie works.
- Throttle: 5 failed logins per username per 15 minutes → 429 with a retry hint.
- Origin check on every non-GET request.

### Operations

- **Start**: `run.bat` → venv python → uvicorn `0.0.0.0:9120`, logging to `logs/server.log`
  with rotation. Autostart via a Startup-folder shortcut, matching WatchParty and the MC bridge;
  the launcher has a port guard so it is idempotent.
- **Firewall**: one inbound rule for TCP 9120 on private networks (the first bind usually
  prompts; otherwise one elevated `netsh advfirewall` command, run once).
- **Backup**: after each save, and nightly at 03:30, `sqlite3 .backup` to
  `backups/fuel-YYYYMMDD-HHMM.db` (keep 30), plus a weekly copy to
  `\\192.168.50.28\DerekPCBackup\fuel-log\` (keep 12). On demand in Settings too.
- **Outside access**: not in v1. Later, one ingress line in the existing cloudflared config
  (`fuel.trihardgaming.com → 127.0.0.1:9120`) gives HTTPS from anywhere; the app's own login is
  then the only gate, which is why the auth above isn't an afterthought.

### Testing

- `pytest` unit: scrypt hash/verify and parameter round-trip; miles/MPG derivation including
  first-fill, out-of-order mileage and truck changes; rolling-median outlier detection;
  local-day and DST boundary math; CSV serialization; report totals equal the sum of their rows.
- `pytest` API (FastAPI TestClient, temp DB): login/throttle/logout; entry create → validation →
  confirm flow; duplicate guard; soft delete → restore; role scoping once roles exist.
- Manual: real login on the phone over LAN, a week of test entries, then check a report and a
  CSV against a hand count.

### What's left to the builder

- Visual details, icon set, microcopy.
- Exact scrypt parameters (start at the values above; measure login latency on PC1).
- Whether the dashboard sparkline grows into a full chart screen — only if it stays
  dependency-free.

## Rollout for the "just for me, testing" phase

1. Build and run on `http://192.168.50.18:9120` with one seeded account.
2. Derek logs a week of real fills from his phone.
3. Review reports against reality; adjust fields and validation before any multi-user work.
4. Only then: add the driver role and per-user entry scoping the schema already supports.
