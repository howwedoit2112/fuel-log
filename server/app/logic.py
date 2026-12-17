"""Derivation and reporting — the same math the phone app uses.

Miles and MPG are never stored. Per truck, ordered by odometer:
  miles = mileage(n) - mileage(n-1)
  MPG closes only on a full fill: miles accumulated since the last full fill
  divided by the gallons added since then. Partials carry forward.
"""
from __future__ import annotations

import csv
import io
import sqlite3
from datetime import datetime
from zoneinfo import ZoneInfo

TZ = ZoneInfo("America/Indiana/Indianapolis")

ENTRY_SQL = """
SELECT e.*, u.display_name AS user_name
FROM entries e JOIN users u ON u.id = e.user_id
"""


def local_dt(ms: int) -> datetime:
    return datetime.fromtimestamp(ms / 1000, tz=TZ)


def compute(ordered: list[sqlite3.Row]) -> dict[int, dict]:
    out: dict[int, dict] = {}
    prev = None
    miles_since_full = 0
    gallons_since_full = 0
    for e in ordered:
        if prev is None or e["odometer_reset"]:
            out[e["id"]] = {"delta_miles": None, "interval_miles": None,
                            "interval_gallons_milli": None, "mpg": None}
            miles_since_full = 0
            gallons_since_full = 0
            prev = e
            continue
        delta = e["mileage"] - prev["mileage"]
        miles_since_full += delta
        gallons_since_full += e["gallons_milli"]
        if e["is_full"]:
            mpg = (miles_since_full * 1000.0 / gallons_since_full) if gallons_since_full > 0 else None
            out[e["id"]] = {
                "delta_miles": delta,
                "interval_miles": miles_since_full,
                "interval_gallons_milli": gallons_since_full,
                "mpg": mpg,
            }
            miles_since_full = 0
            gallons_since_full = 0
        else:
            out[e["id"]] = {"delta_miles": delta, "interval_miles": None,
                            "interval_gallons_milli": None, "mpg": None}
        prev = e
    return out


def _series(c: sqlite3.Connection, truck_id: int) -> list[sqlite3.Row]:
    # mileage > 0: a tank-only fill (no odometer) never participates in miles/MPG maths.
    return c.execute(
        ENTRY_SQL + "WHERE e.truck_id = ? AND e.deleted_at IS NULL AND e.mileage > 0 "
                    "ORDER BY e.mileage ASC, e.logged_at ASC, e.id ASC",
        (truck_id,),
    ).fetchall()


def entry_views(
    c: sqlite3.Connection,
    from_ms: int | None = None,
    to_ms: int | None = None,
    truck_id: int | None = None,
    user_id: int | None = None,
    include_deleted: bool = False,
) -> list[dict]:
    computed: dict[int, dict] = {}
    for t in c.execute("SELECT id FROM trucks").fetchall():
        computed.update(compute(_series(c, t["id"])))

    where, args = [], []
    if not include_deleted:
        where.append("e.deleted_at IS NULL")
    if from_ms is not None:
        where.append("e.logged_at >= ?")
        args.append(from_ms)
    if to_ms is not None:
        where.append("e.logged_at < ?")
        args.append(to_ms)
    if truck_id is not None:
        where.append("e.truck_id = ?")
        args.append(truck_id)
    if user_id is not None:
        where.append("e.user_id = ?")
        args.append(user_id)

    sql = ENTRY_SQL + ("WHERE " + " AND ".join(where) if where else "") + \
        " ORDER BY e.logged_at DESC, e.id DESC"
    rows = c.execute(sql, tuple(args)).fetchall()

    out = []
    for e in rows:
        d = dict(e)
        d.update(computed.get(e["id"], {"delta_miles": None, "interval_miles": None,
                                        "interval_gallons_milli": None, "mpg": None}))
        d["gallons"] = e["gallons_milli"] / 1000.0
        d["logged_at_iso"] = local_dt(e["logged_at"]).isoformat(timespec="seconds")
        out.append(d)
    return out


def _agg(views: list[dict]) -> dict:
    gallons = sum(v["gallons_milli"] for v in views)
    miles = sum(v["interval_miles"] or 0 for v in views)
    mpg_gallons = sum(v["interval_gallons_milli"] or 0 for v in views)
    return {
        "gallons_milli": gallons,
        "gallons": gallons / 1000.0,
        "fills": len(views),
        "miles": miles,
        "mpg": (miles * 1000.0 / mpg_gallons) if mpg_gallons else None,
    }


def totals(c: sqlite3.Connection, from_ms: int, to_ms: int) -> dict:
    return _agg(entry_views(c, from_ms, to_ms))


def totals_by(c: sqlite3.Connection, from_ms: int, to_ms: int, group: str) -> list[dict]:
    views = entry_views(c, from_ms, to_ms)
    if group == "truck":
        key = lambda v: v["truck_number"]
        label = "truck"
    elif group == "driver":
        key = lambda v: v["user_name"]
        label = "driver"
    elif group == "day":
        key = lambda v: local_dt(v["logged_at"]).strftime("%Y-%m-%d")
        label = "day"
    else:
        raise ValueError("group must be truck|driver|day")

    buckets: dict[str, list[dict]] = {}
    for v in views:
        buckets.setdefault(key(v), []).append(v)

    out = []
    for name in sorted(buckets):
        row = {label: name}
        row.update(_agg(buckets[name]))
        out.append(row)
    return out


def csv_export(c: sqlite3.Connection, from_ms: int, to_ms: int) -> str:
    buf = io.StringIO()
    w = csv.writer(buf, lineterminator="\n")
    w.writerow(["date", "time", "truck", "driver", "gallons", "mileage", "miles", "mpg", "full", "note", "id"])
    for v in sorted(entry_views(c, from_ms, to_ms), key=lambda x: x["logged_at"]):
        dt = local_dt(v["logged_at"])
        w.writerow([
            dt.strftime("%Y-%m-%d"),
            dt.strftime("%I:%M %p").lstrip("0"),
            v["truck_number"],
            v["user_name"],
            f"{v['gallons_milli'] / 1000.0:.3f}",
            v["mileage"] if v["mileage"] else "",
            v["interval_miles"] if v["interval_miles"] is not None else "",
            f"{v['mpg']:.3f}" if v["mpg"] else "",
            "yes" if v["is_full"] else "no",
            v["note"] or "",
            v["id"],
        ])
    return buf.getvalue()
