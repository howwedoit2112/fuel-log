# Fuel Log — Android app

A single-driver fuel log: truck, gallons, odometer → weekly/monthly totals, miles, and MPG.
Data lives in SQLite on the phone and mirrors to the NAS over SMB after every change, so
logging works at the pump with no signal and the numbers land on `\\192.168.50.28` whenever
you are on the home network.

**APK:** `dist/FuelLog-0.1.0.apk` (debug-signed, sideload — no Play Store)
**Package:** `net.trihardgaming.fuellog` · min Android 11 (API 30)

## First run

1. Install the APK (tap it in Files, allow "install unknown apps" for the file manager).
2. **Settings → TRUCKS → Add** — add your truck numbers (e.g. `117`).
3. **Settings → NAS SYNC** — host/share/folder/user are pre-filled
   (`192.168.50.28` / `AI` / `fuel-log` / `dthomas`). Type your NAS **password**, tap **Save**,
   then **Test**, then **Sync now**. You want "Connected … folder 'fuel-log' is ready."
4. Home screen: pick the truck, type gallons and the odometer, Save.

## What it writes to the NAS

```
\\192.168.50.28\AI\fuel-log\fuel-log.json     full snapshot (trucks, entries, derived miles/mpg)
\\192.168.50.28\AI\fuel-log\fuel-log.csv      same rows, Excel-friendly
\\192.168.50.28\AI\fuel-log\backup\            timestamped JSON, newest 30 kept
```

Sync runs on launch and after every add/edit/delete. Off the home network it fails quietly and
catches up next time; **Settings → Sync now** forces it. The phone's copy is authoritative —
the NAS is a mirror, so a stale NAS file never overwrites real data.

## How the numbers work

- **Miles** = odometer difference from that truck's previous fill.
- **MPG** = miles ÷ gallons since the last *full* fill (fill-to-full). A partial fill carries its
  miles and gallons into the next full fill instead of reporting a false MPG.
- **Odometer reset** (replaced cluster, or a typo you confirmed) starts a new segment, so no
  negative miles ever appear.
- **Outliers** on the Dashboard: a fill more than 20% below that truck's median MPG — the leak /
  bad injector / mistyped-odometer detector.

## Screens

| Tab | What it does |
|---|---|
| Log | Live clock, truck picker (shows last odometer), gallons, odometer, note, full-tank toggle, Undo after save |
| History | Filter by truck / range, per-fill miles & MPG, edit, soft-delete, restore |
| Dashboard | Week / month / all-time gallons, miles, MPG; per-truck table; MPG sparklines; outliers |
| Reports | Any range (or Mon–Sun week / calendar month), by truck or by day, totals row, CSV export to Downloads |
| Settings | NAS credentials + test/sync, trucks, JSON/CSV export, demo data for testing |

## Build

```bash
cd android
/d/Android/tools/gradle-8.13/bin/gradle.bat assembleDebug --console=plain
# APK: android/app/build/outputs/apk/debug/app-debug.apk
```

JDK 21 · AGP 8.9.1 · Gradle 8.13 · compileSdk 36 · Kotlin 2.0.21 · Compose (BOM 2024.09.03).
Unit tests (MPG / partials / odometer-reset math): `gradle testDebugUnitTest` — 4 tests, green.

## Verified

- Builds clean; 4/4 unit tests on the derivation math pass.
- Launched on Android 11 (NVIDIA Shield TV) — Log, History, Dashboard, Reports and Settings all
  render, no crash, layout intact (screenshots in the session).
- NAS share `AI` confirmed writable from PC1.

**Not yet verified:** the SMB upload from the phone itself (needs your NAS password typed into
Settings), and real-device use on the V60/Fold. If **Test** fails, the message says why — most
likely a wrong password or a firewall on the NAS side.

---

# v0.2 — shared log for 5 people

The phone is no longer the database. Five phones, one dataset: the app talks to a small server
on PC1 over HTTPS through the existing Cloudflare tunnel.

```
phone app ──HTTPS──▶ fuel.trihardgaming.com ──tunnel──▶ 127.0.0.1:9120 (FastAPI) ──▶ fuel.db
   │                                                                                 │
   └── local SQLite copy (works with no signal, pushes when it can) ◀────────────────┘
```

- **Server**: `server/` — FastAPI + SQLite, stdlib scrypt password hashing, bearer sessions
  (30-day sliding), login throttling (5 tries / 15 min), every entry carries a `client_uuid` so
  an offline retry can never double-log a fill.
- **Accounts**: per person, made by the admin. Drivers see everyone's fills (it is one fleet log)
  but can only edit or delete their own.
- **Offline**: a fill is written to the phone first, then pushed. No signal at the pump just
  means it lands on the server a few minutes later.

## Accounts

```bash
cd D:\AISHIT\hermesworkspace\projects\fuel-log\server
.venv\Scripts\python.exe -m app.manage list
.venv\Scripts\python.exe -m app.manage create-user -u mike -d "Mike Smith" --role driver
.venv\Scripts\python.exe -m app.manage reset-password -u mike
```

Existing: **derek** (admin) and **tester** (driver). Temporary passwords are in
`server/FIRST-LOGINS.txt` — change both before handing anything out.

## Server operations

- Runs from a Startup shortcut: `FuelLog.lnk` → `C:\Users\Derek\bin\fuel-log.vbs` →
  `fuel-log.cmd` (self-restarting loop, same shape as the cloudflared launcher).
- Log: `C:\Users\Derek\AppData\Local\hermes\logs\fuel-log.log`
- Health: `https://fuel.trihardgaming.com/api/health` · local `http://127.0.0.1:9120/api/health`
- Bind is **loopback only**; the tunnel is the only way in. TLS terminates at Cloudflare.
- Cloudflare: ingress rule in `~/.cloudflared/config.yml` + CNAME `fuel` → tunnel `aishit`.
- Restart: kill the `cmd.exe` running `fuel-log.cmd` — the loop brings it back in 5 s.
- Database: `server/data/fuel.db` (back it up; the phone also keeps its own copy).

## Verified for v0.2

- 9/9 server tests (`pytest`): login, throttling, idempotent entries, confirm-required on a
  lower odometer, report math, CSV, admin-only user management, weak-password rejection.
- Live through Cloudflare: login → create fill → sync → report, from outside the LAN.
- On the NVIDIA Shield (Android 11): signed in through the public URL, pulled existing fills,
  logged a new fill, saw "Saved 770 mi · 5.05 MPG", and the server recorded it as a third fill
  attributed to Derek Thomas.

**Caveats:** the three fills currently in the database are test rows (truck 117). Delete them in
History when you start logging for real. Cloudflare's bot rules reject some scripted clients —
the app sends its own User-Agent; `python-urllib` gets a 1010 block, which is expected and
harmless.

---

# v0.3 — splash screen + self-service accounts

The app now opens on a login screen. Signed-out users see `FUEL LOG`, a server line, and either
**Sign in** or **Create account**; a successful login or sign-up drops them straight into the Log
tab with the fleet's data already pulled.

## Creating accounts without the CLI

**Create account** asks for a name, username, password and the shared **sign-up code**:

```
python -m app.manage signup-code            # print it
python -m app.manage signup-code --rotate   # replace it (old one stops working)
```

The current code is also written to `server/FIRST-LOGINS.txt`. Send it to whoever you're
inviting; they self-register in the app, land as a `driver`, and can log fills immediately.
The code is required because the hostname is on the public internet — without it anyone could
create an account. Registration is throttled per IP (5 tries / 15 min) and every attempt is
audited.

Accounts created via sign-up get `role = driver`: they can log and read the fleet, but cannot
manage users, rotate the code, or edit someone else's fill. Admin-only actions stay with `derek`.

## Verified for v0.3

- 12/12 server tests, including: wrong sign-up code → 403, duplicate username → 409, short
  password → 422, and a registration that returns a token which works immediately.
- On the Android device: splash → **Create account** → typed name/username/password/code →
  account created on the server as `driver` → app went straight to the Log screen with the
  existing fleet data. The throwaway account was deleted afterwards.
- Field-to-field focus now advances on the keyboard's Next key (it did not before).

---

# v0.4 — NAS mirror moved to the server

The phone no longer speaks SMB at all. **Every client request goes to
`https://fuel.trihardgaming.com` and nothing else** — the server (on the LAN, with write access
to the share) writes the NAS copy.

Why: from cellular, `192.168.50.28:445` is unreachable, and the app surfaced
`STATUS_LOGON_FAILURE (0x0000006d)` — which reads like a bad password but was really "no route to
that host". SMB cannot be tunnelled through Cloudflare's HTTP proxy, so the phone must never try.

What the server does now (`server/app/nas.py`):

- after every write (entry create/edit/delete, truck changes, account changes) a debounced
  background thread rewrites `\\192.168.50.28\AI\fuel-log\`:
  `fuel-log.json`, `fuel-log.csv`, and `backup/fuel-log-<timestamp>.json` (newest 30 kept);
- failures never break the API — they land in `mirror.last_status` and in the server log;
- `GET /api/health` reports the last mirror result; `POST /api/mirror` (admin) forces a write.

The app's Settings now shows a **BACKUP** card that names the NAS path and offers local
JSON/CSV export to `Downloads/FuelLog`, with no credentials to type. The `smbj`/`bouncycastle`
dependencies are gone: the APK dropped from 31.5 MB to 22.9 MB.

Also in 0.4: trucks are managed through the API (`POST/PATCH /api/trucks`), so a truck added on
one phone shows up on everyone's, and only an admin account gets the Add/Edit controls.

**Verified:** mirror fires from a public API call (`3 fills -> \\192.168.50.28\AI\fuel-log at
13:48:11`, files rewritten on the share); app sign-in, sync and Settings render clean with no
NAS error; 12/12 server tests still green with mirroring disabled under test.



