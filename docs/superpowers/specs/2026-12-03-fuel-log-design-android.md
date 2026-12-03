# Fuel Log — Android design note

**Date:** 2026-12-03 · **Status:** built (v0.1.0), supersedes the local-web design

## What changed from the web design

Derek wants an **Android app**, data **on the NAS**, installing the APK himself. That removes
the FastAPI server, the browser client, and the login entirely — the phone's lock screen is the
authentication, and there is no multi-user surface to secure yet.

## Architecture

- **Kotlin + Jetpack Compose (Material3)**, single Activity, five tabs. No framework, no web
  layer, no build step for assets.
- **SQLite on device (`fuel.db`) is the source of truth.** Logging works with no network, which
  matters at a fuel pump.
- **NAS is a mirror, not the master.** Every mutation writes a full JSON + CSV snapshot to
  `\\192.168.50.28\AI\fuel-log\` over SMB2/3 (`smbj`), plus a timestamped backup (newest 30
  kept). A phone that is off-network simply retries next launch; a stale NAS file can never
  overwrite real data.
- **No credentials in the app's config file** — NAS user/password live in the app's private
  SharedPreferences, entered once in Settings.

## Data model

```
trucks(id, number UNIQUE, label, is_active, sort_order)
entries(id, truck_id, truck_number, gallons_milli, mileage, is_full, odometer_reset,
        note, logged_at, created_at, updated_at, edited, deleted_at)
```

- **Gallons as integer thousandths** — sums are exact, no float drift in reports or CSV.
- **`truck_number` snapshotted** on each entry; trucks are deactivated, never deleted.
- **Soft deletes** (`deleted_at`) with Undo and Restore; nothing is destroyed.
- Derived numbers (miles, MPG, intervals) are **computed on read**, never stored.

## Rules that protect the numbers

1. **Mileage must advance.** A reading at or below the truck's last odometer asks first, and on
   confirm marks `odometer_reset` so the series starts a new segment (no negative miles).
2. **A jump over 1,500 miles** in one interval asks first.
3. **Full vs partial fill.** MPG only closes on a full tank; partials carry miles and gallons
   into the next full fill. Without this, one cash fill poisons every downstream MPG and the
   outlier detector.
4. **Same-truck-same-day** already logged → confirm prompt naming the existing fill.
5. **Double-tap guard**: identical fill within 60 s returns the existing row.
6. **Outliers**: any fill more than 20% below the truck's rolling median (last 10 full fills).

## Deliberately out of scope for v0.1

Multi-driver roles (schema already carries `users`-shaped room via `truck_number` snapshots and
`edited` flags), receipts, price per gallon, IFTA/state tax math, remote access, Play Store
distribution, and encryption of the NAS password at rest (app-private prefs only).

## Verification carried out

Build clean (AGP 8.9.1 / Gradle 8.13 / compileSdk 36), 4/4 unit tests on the derivation math
(full fills, partial carry-over, odometer reset, no-MPG-yet), and a real launch on Android 11
with every tab rendering.

Unverified at delivery: the SMB upload path (needs Derek's NAS password) and use on the V60.
