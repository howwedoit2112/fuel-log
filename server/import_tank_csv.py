"""Import a checked shop-tank CSV into the fuel log.

The paper sheets have Date / Gallons / Unit # only — no odometer — so every row lands as a
tank-only fill (mileage 0). Miles and MPG are untouched: the server excludes mileage = 0 from
the per-truck series, so these rows add to gallon totals and nothing else.

    .venv\\Scripts\\python.exe import_tank_csv.py imports\\file.csv --dry-run
    .venv\\Scripts\\python.exe import_tank_csv.py imports\\file.csv

CSV columns: row, page, date_written, date, gallons, unit, confidence, note
`date` must be YYYY-MM-DD (blank rows are skipped and reported). `gallons` blank = skipped.

Safe to re-run: each row's client_uuid is derived from its date + unit + gallons, and the
server returns the existing entry instead of creating a duplicate.
"""
from __future__ import annotations

import argparse
import csv
import hashlib
import json
import sqlite3
import sys
import time
import urllib.error
import urllib.request

sys.path.insert(0, ".")

from app import auth  # noqa: E402

BASE = "http://127.0.0.1:9120"
UA = "FuelLog/0.5 (import)"
DB = "data/fuel.db"


def token_for(username: str) -> str:
    with sqlite3.connect(DB) as c:
        c.row_factory = sqlite3.Row
        row = c.execute("SELECT id FROM users WHERE username = ?", (username,)).fetchone()
        if row is None:
            sys.exit(f"no such user: {username}")
        return auth.create_session(c, row["id"])


def call(method: str, path: str, token: str, body: dict | None = None) -> dict:
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(BASE + path, data=data, method=method)
    req.add_header("User-Agent", UA)
    req.add_header("Authorization", f"Bearer {token}")
    if data:
        req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return json.loads(r.read() or b"{}")
    except urllib.error.HTTPError as e:
        sys.exit(f"{method} {path} -> {e.code}: {e.read().decode(errors='replace')}")


def local_noon_ms(date_iso: str) -> int:
    """The sheet has no time of day; noon local keeps the row on the right calendar day
    regardless of DST, and reports group by local day."""
    from datetime import datetime
    from zoneinfo import ZoneInfo
    dt = datetime.fromisoformat(date_iso).replace(hour=12, minute=0, tzinfo=ZoneInfo("America/Indiana/Indianapolis"))
    return int(dt.timestamp() * 1000)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("csv_path")
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--only-ok", action="store_true",
                    help="skip rows whose confidence is not 'ok' (the reviewed CSV flags uncertain reads)")
    ap.add_argument("--user", default="dthomas")
    args = ap.parse_args()

    with open(args.csv_path, newline="", encoding="utf-8") as f:
        rows = list(csv.DictReader(f))

    token = token_for(args.user)
    existing = call("GET", "/api/sync", token)
    trucks = {t["number"]: t["id"] for t in existing["trucks"]}
    print(f"{len(existing['entries'])} entries and {len(trucks)} trucks already on the server")

    skip, excluded, new_units, posted, already = [], [], set(), 0, 0
    for r in rows:
        if args.only_ok and (r.get("confidence") or "").strip() != "ok":
            excluded.append(r["row"])
            continue
        unit = (r["unit"] or "").strip()
        gallons = (r["gallons"] or "").strip()
        date = (r["date"] or "").strip()
        if not gallons or not date or not unit:
            skip.append((r["row"], f"date={date or '-'} gallons={gallons or '-'} unit={unit or '-'}"))
            continue
        gallons_milli = int(round(float(gallons) * 1000))
        if unit not in trucks:
            new_units.add(unit)
            if args.dry_run:
                trucks[unit] = 0        # placeholder: still report the row below
            else:
                trucks[unit] = call("POST", "/api/trucks", token, {"number": unit})["id"]
        uuid = "sheet-" + hashlib.sha1(f"{date}|{unit}|{gallons_milli}".encode()).hexdigest()[:16]
        payload = {
            "truck_id": trucks[unit],
            "gallons_milli": gallons_milli,
            "mileage": 0,
            "is_full": True,
            "note": f"KMT tank sheet {r['date_written']}",
            "logged_at": local_noon_ms(date),
            "client_uuid": uuid,
            "confirm": True,
        }
        if args.dry_run:
            print(f"  row {r['row']:>3} {date} {gallons:>6} gal  unit {unit}"
                  f"   [{r['confidence']}] {r['note']}")
            posted += 1
            continue
        res = call("POST", "/api/entries", token, payload)
        posted += 1
        if res.get("duplicate"):
            print(f"  row {r['row']:>3} already present (id {res['id']})")

    verb = "would post" if args.dry_run else "posted"
    tail = "" if args.dry_run else ", created trucks: " + (", ".join(sorted(new_units)) if new_units else "none")
    print(f"\n{verb} {posted} fills{tail}")
    if args.dry_run and new_units:
        print(f"would create {len(new_units)} trucks: {', '.join(sorted(new_units))}")
    if excluded:
        print(f"excluded {len(excluded)} rows with confidence != ok (--only-ok): rows {', '.join(excluded)}")
    if skip:
        print(f"skipped {len(skip)} incomplete rows:")
        for row_id, why in skip:
            print(f"  row {row_id}: {why}")
    if not args.dry_run:
        print(json.dumps(call("POST", "/api/mirror", token), indent=2))


if __name__ == "__main__":
    main()
