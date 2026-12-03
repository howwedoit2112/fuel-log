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
