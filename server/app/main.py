"""Fuel Log API — FastAPI + SQLite, meant to sit behind the Cloudflare tunnel."""
from __future__ import annotations

import hmac
import sqlite3
import time
from typing import Literal, Optional

from fastapi import Depends, FastAPI, Header, HTTPException, Request
from fastapi.responses import JSONResponse, PlainTextResponse
from pydantic import BaseModel, Field

from . import auth, db, logic
from .nas import mirror

app = FastAPI(title="Fuel Log", version="0.5.0")


@app.exception_handler(HTTPException)
async def http_error_handler(request: Request, exc: HTTPException):
    """Return {"error": {...}} flat instead of FastAPI's {"detail": ...} wrapper."""
    detail = exc.detail
    if isinstance(detail, dict) and "error" in detail:
        return JSONResponse(status_code=exc.status_code, content=detail)
    return JSONResponse(status_code=exc.status_code,
                        content={"error": {"code": "http_error", "message": str(detail)}})

GALLONS_WARN_MILLI = 500_000
MILEAGE_JUMP_WARN = 1_500


def get_conn():
    c = db.connect()
    try:
        yield c
    finally:
        c.close()


def current_user(
    authorization: Optional[str] = Header(default=None),
    c: sqlite3.Connection = Depends(get_conn),
) -> sqlite3.Row:
    if not authorization or not authorization.lower().startswith("bearer "):
        raise HTTPException(401, {"error": {"code": "unauthorized", "message": "Missing token"}})
    user = auth.session_user(c, authorization.split(" ", 1)[1].strip())
    if user is None:
        raise HTTPException(401, {"error": {"code": "unauthorized", "message": "Session expired"}})
    return user


def require_admin(user: sqlite3.Row = Depends(current_user)) -> sqlite3.Row:
    if user["role"] != "admin":
        raise HTTPException(403, {"error": {"code": "forbidden", "message": "Admin only"}})
    return user


def now_ms() -> int:
    return int(time.time() * 1000)


def audit(c: sqlite3.Connection, actor: int | None, action: str, target: str | None, detail: str | None = None):
    c.execute(
        "INSERT INTO audit_log (actor_user_id, action, target, detail, ts) VALUES (?,?,?,?,?)",
        (actor, action, target, detail, now_ms()),
    )


# --------------------------------------------------------------------- models

class LoginIn(BaseModel):
    username: str
    password: str


class RegisterIn(BaseModel):
    username: str
    display_name: str
    password: str
    code: str


class EntryIn(BaseModel):
    truck_id: int
    gallons_milli: int = Field(gt=0)
    # 0 = odometer not recorded (fill taken from a shop-tank sheet). Miles/MPG maths skips it.
    mileage: int = Field(ge=0)
    is_full: bool = True
    note: Optional[str] = None
    logged_at: Optional[int] = None
    client_uuid: Optional[str] = None
    confirm: bool = False


class EntryPatch(BaseModel):
    truck_id: Optional[int] = None
    gallons_milli: Optional[int] = Field(default=None, gt=0)
    mileage: Optional[int] = Field(default=None, gt=0)
    is_full: Optional[bool] = None
    note: Optional[str] = None
    logged_at: Optional[int] = None


class UserIn(BaseModel):
    username: str
    display_name: str
    password: str
    role: Literal["admin", "driver"] = "driver"


class UserPatch(BaseModel):
    display_name: Optional[str] = None
    role: Optional[Literal["admin", "driver"]] = None
    is_active: Optional[bool] = None


class PasswordIn(BaseModel):
    password: str


class TruckIn(BaseModel):
    number: str
    label: Optional[str] = None
    is_active: bool = True


# ---------------------------------------------------------------------- health

@app.get("/api/health")
def health():
    return {"ok": True, "service": "fuel-log", "version": app.version, "nas": mirror.last_status}


@app.post("/api/mirror")
def mirror_now(admin: sqlite3.Row = Depends(require_admin)):
    """Write the NAS snapshot now (admin). Normal writes mirror automatically."""
    try:
        return {"ok": True, "status": mirror.write_now()}
    except Exception as exc:  # noqa: BLE001
        raise HTTPException(500, {"error": {"code": "mirror_failed", "message": str(exc)}})


# ------------------------------------------------------------------------ auth

@app.post("/api/login")
def login(body: LoginIn, request: Request, c: sqlite3.Connection = Depends(get_conn)):
    ip = request.client.host if request.client else "unknown"
    username = body.username.strip().lower()
    if auth.throttled(c, username, ip):
        raise HTTPException(429, {"error": {"code": "throttled",
                                           "message": "Too many tries. Wait 15 minutes."}})
    row = c.execute("SELECT * FROM users WHERE lower(username) = ? AND is_active = 1", (username,)).fetchone()
    if row is None or not auth.verify_password(
        body.password, row["pw_hash"], row["pw_salt"], row["pw_n"], row["pw_r"], row["pw_p"]
    ):
        auth.record_failure(c, username, ip)
        raise HTTPException(401, {"error": {"code": "bad_credentials",
                                           "message": "Wrong username or password."}})
    auth.clear_failures(c, username)
    token = auth.create_session(c, row["id"])
    audit(c, row["id"], "login", row["username"])
    c.commit()
    mirror.schedule()
    return {
        "token": token,
        "user": {"id": row["id"], "username": row["username"],
                 "display_name": row["display_name"], "role": row["role"]},
    }


@app.post("/api/logout")
def logout(authorization: Optional[str] = Header(default=None),
           c: sqlite3.Connection = Depends(get_conn)):
    if authorization and authorization.lower().startswith("bearer "):
        auth.revoke_session(c, authorization.split(" ", 1)[1].strip())
    return {"ok": True}


@app.post("/api/register")
def register(body: RegisterIn, request: Request, c: sqlite3.Connection = Depends(get_conn)):
    """Self-service sign-up, gated by the shared sign-up code so randoms can't join."""
    ip = request.client.host if request.client else "unknown"
    bucket = "_register"
    if auth.throttled(c, bucket, ip):
        raise HTTPException(429, {"error": {"code": "throttled",
                                           "message": "Too many tries. Wait 15 minutes."}})

    expected = db.signup_code(c)
    if not expected or not hmac.compare_digest(body.code.strip(), expected):
        auth.record_failure(c, bucket, ip)
        raise HTTPException(403, {"error": {"code": "bad_code",
                                            "message": "That sign-up code isn't right."}})

    username = body.username.strip().lower()
    display = body.display_name.strip() or username
    if len(username) < 3:
        raise HTTPException(422, {"error": {"code": "bad_username",
                                            "message": "Username needs at least 3 characters."}})
    if len(body.password) < 8:
        raise HTTPException(422, {"error": {"code": "weak_password",
                                            "message": "Use at least 8 characters."}})
    if c.execute("SELECT 1 FROM users WHERE lower(username) = ?", (username,)).fetchone():
        raise HTTPException(409, {"error": {"code": "exists",
                                            "message": "That username is taken."}})

    pw_hash, salt, n, r, p = auth.hash_password(body.password)
    cur = c.execute(
        "INSERT INTO users (username, display_name, role, pw_hash, pw_salt, pw_n, pw_r, pw_p, is_active, created_at) "
        "VALUES (?,?,'driver',?,?,?,?,?,1,?)",
        (username, display, pw_hash, salt, n, r, p, now_ms()),
    )
    user_id = int(cur.lastrowid or 0)
    audit(c, user_id, "user_register", username, f"from {ip}")
    c.commit()
    mirror.schedule()

    auth.clear_failures(c, bucket)
    token = auth.create_session(c, user_id)
    return {
        "token": token,
        "user": {"id": user_id, "username": username, "display_name": display, "role": "driver"},
    }


@app.get("/api/signup-code")
def get_signup_code(c: sqlite3.Connection = Depends(get_conn),
                    admin: sqlite3.Row = Depends(require_admin)):
    return {"code": db.signup_code(c)}


@app.post("/api/signup-code/rotate")
def rotate_signup_code(c: sqlite3.Connection = Depends(get_conn),
                       admin: sqlite3.Row = Depends(require_admin)):
    code = db.rotate_signup_code(c)
    audit(c, admin["id"], "signup_code_rotate", None)
    c.commit()
    mirror.schedule()
    return {"code": code}


@app.get("/api/me")
def me(user: sqlite3.Row = Depends(current_user)):
    return {"id": user["id"], "username": user["username"],
            "display_name": user["display_name"], "role": user["role"]}


# ------------------------------------------------------------------------ sync

@app.get("/api/sync")
def sync(c: sqlite3.Connection = Depends(get_conn), user: sqlite3.Row = Depends(current_user)):
    """Everything the phone needs: trucks, drivers, and every entry (deleted ones flagged)."""
    trucks = [dict(r) for r in c.execute(
        "SELECT id, number, label, is_active, sort_order FROM trucks ORDER BY sort_order, number"
    ).fetchall()]
    users = [dict(r) for r in c.execute(
        "SELECT id, username, display_name, role, is_active FROM users ORDER BY display_name"
    ).fetchall()]
    entries = logic.entry_views(c, include_deleted=True)
    return {
        "server_time": now_ms(),
        "me": {"id": user["id"], "username": user["username"],
               "display_name": user["display_name"], "role": user["role"]},
        "trucks": trucks,
        "users": users,
        "entries": entries,
    }


# --------------------------------------------------------------------- entries

def _validate(c: sqlite3.Connection, truck_id: int, mileage: int, gallons_milli: int) -> list[str]:
    reasons: list[str] = []
    truck = c.execute("SELECT id, number FROM trucks WHERE id = ?", (truck_id,)).fetchone()
    if truck is None:
        raise HTTPException(422, {"error": {"code": "bad_truck", "message": "Unknown truck."}})
    if mileage <= 0:
        # Tank-only fill: gallons recorded from a shop-tank sheet, no odometer to compare.
        return reasons
    last = c.execute(
        "SELECT MAX(mileage) AS m FROM entries WHERE truck_id = ? AND deleted_at IS NULL "
        "AND mileage > 0", (truck_id,)
    ).fetchone()["m"]
    if last is not None:
        if mileage <= last:
            reasons.append(f"Odometer reads {mileage:,}, but this truck's last fill was at {last:,}. "
                           "Saving starts a new odometer segment.")
        elif mileage - last > MILEAGE_JUMP_WARN:
            reasons.append(f"That is {mileage - last:,} miles since the last fill.")
    if gallons_milli > GALLONS_WARN_MILLI:
        reasons.append(f"{gallons_milli / 1000:.1f} gallons in one fill is a lot.")
    return reasons


@app.post("/api/entries")
def create_entry(body: EntryIn, c: sqlite3.Connection = Depends(get_conn),
                 user: sqlite3.Row = Depends(current_user)):
    if body.client_uuid:
        existing = c.execute("SELECT * FROM entries WHERE client_uuid = ?", (body.client_uuid,)).fetchone()
        if existing is not None:
            return {"id": existing["id"], "duplicate": True}

    reasons = _validate(c, body.truck_id, body.mileage, body.gallons_milli)
    if reasons and not body.confirm:
        raise HTTPException(409, {"error": {"code": "confirm_required", "reasons": reasons}})

    truck = c.execute("SELECT * FROM trucks WHERE id = ?", (body.truck_id,)).fetchone()
    last = c.execute(
        "SELECT MAX(mileage) AS m FROM entries WHERE truck_id = ? AND deleted_at IS NULL", (body.truck_id,)
    ).fetchone()["m"]
    reset = 1 if (last is not None and 0 < body.mileage <= last) else 0
    ts = now_ms()
    cur = c.execute(
        "INSERT INTO entries (client_uuid, user_id, truck_id, truck_number, gallons_milli, mileage, "
        "is_full, odometer_reset, note, logged_at, created_at, updated_at, edited) "
        "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,0)",
        (body.client_uuid, user["id"], truck["id"], truck["number"], body.gallons_milli, body.mileage,
         1 if body.is_full else 0, reset, (body.note or "").strip() or None,
         body.logged_at or ts, ts, ts),
    )
    audit(c, user["id"], "entry_create", str(cur.lastrowid), f"truck {truck['number']} {body.gallons_milli/1000:.1f} gal")
    c.commit()
    mirror.schedule()
    return {"id": cur.lastrowid, "odometer_reset": bool(reset)}


@app.patch("/api/entries/{entry_id}")
def update_entry(entry_id: int, body: EntryPatch, c: sqlite3.Connection = Depends(get_conn),
                 user: sqlite3.Row = Depends(current_user)):
    row = c.execute("SELECT * FROM entries WHERE id = ?", (entry_id,)).fetchone()
    if row is None:
        raise HTTPException(404, {"error": {"code": "not_found", "message": "No such entry."}})
    if user["role"] != "admin" and row["user_id"] != user["id"]:
        raise HTTPException(403, {"error": {"code": "forbidden", "message": "Not your entry."}})

    truck_id = body.truck_id or row["truck_id"]
    truck = c.execute("SELECT * FROM trucks WHERE id = ?", (truck_id,)).fetchone()
    if truck is None:
        raise HTTPException(422, {"error": {"code": "bad_truck", "message": "Unknown truck."}})
    mileage = body.mileage if body.mileage is not None else row["mileage"]
    prev_max = c.execute(
        "SELECT MAX(mileage) AS m FROM entries WHERE truck_id = ? AND deleted_at IS NULL AND id <> ?",
        (truck_id, entry_id),
    ).fetchone()["m"]
    reset = 1 if (prev_max is not None and mileage <= prev_max) else 0

    c.execute(
        "UPDATE entries SET truck_id=?, truck_number=?, gallons_milli=?, mileage=?, is_full=?, "
        "odometer_reset=?, note=?, logged_at=?, updated_at=?, edited=1 WHERE id=?",
        (truck["id"], truck["number"],
         body.gallons_milli if body.gallons_milli is not None else row["gallons_milli"],
         mileage,
         1 if (body.is_full if body.is_full is not None else bool(row["is_full"])) else 0,
         reset,
         body.note if body.note is not None else row["note"],
         body.logged_at if body.logged_at is not None else row["logged_at"],
         now_ms(), entry_id),
    )
    audit(c, user["id"], "entry_edit", str(entry_id))
    c.commit()
    mirror.schedule()
    return {"ok": True}


@app.delete("/api/entries/{entry_id}")
def delete_entry(entry_id: int, c: sqlite3.Connection = Depends(get_conn),
                 user: sqlite3.Row = Depends(current_user)):
    row = c.execute("SELECT * FROM entries WHERE id = ?", (entry_id,)).fetchone()
    if row is None:
        raise HTTPException(404, {"error": {"code": "not_found", "message": "No such entry."}})
    if user["role"] != "admin" and row["user_id"] != user["id"]:
        raise HTTPException(403, {"error": {"code": "forbidden", "message": "Not your entry."}})
    c.execute("UPDATE entries SET deleted_at = ? WHERE id = ?", (now_ms(), entry_id))
    audit(c, user["id"], "entry_delete", str(entry_id))
    c.commit()
    mirror.schedule()
    return {"ok": True}


@app.post("/api/entries/{entry_id}/restore")
def restore_entry(entry_id: int, c: sqlite3.Connection = Depends(get_conn),
                  user: sqlite3.Row = Depends(current_user)):
    if user["role"] != "admin":
        raise HTTPException(403, {"error": {"code": "forbidden", "message": "Admin only."}})
    c.execute("UPDATE entries SET deleted_at = NULL WHERE id = ?", (entry_id,))
    audit(c, user["id"], "entry_restore", str(entry_id))
    c.commit()
    mirror.schedule()
    return {"ok": True}


# --------------------------------------------------------------------- reports

@app.get("/api/reports/summary")
def report_summary(from_ms: int, to_ms: int,
                   group: Literal["truck", "day", "driver"] = "truck",
                   c: sqlite3.Connection = Depends(get_conn),
                   user: sqlite3.Row = Depends(current_user)):
    return {
        "from": from_ms,
        "to": to_ms,
        "group": group,
        "totals": logic.totals(c, from_ms, to_ms),
        "rows": logic.totals_by(c, from_ms, to_ms, group),
    }


@app.get("/api/reports/export.csv", response_class=PlainTextResponse)
def report_csv(from_ms: int, to_ms: int, c: sqlite3.Connection = Depends(get_conn),
               user: sqlite3.Row = Depends(current_user)):
    body = logic.csv_export(c, from_ms, to_ms)
    return PlainTextResponse(body, media_type="text/csv",
                             headers={"Content-Disposition": "attachment; filename=fuel-log.csv"})


# ----------------------------------------------------------------------- admin

@app.get("/api/users")
def list_users(c: sqlite3.Connection = Depends(get_conn), user: sqlite3.Row = Depends(current_user)):
    return [dict(r) for r in c.execute(
        "SELECT id, username, display_name, role, is_active, created_at FROM users ORDER BY display_name"
    ).fetchall()]


@app.post("/api/users")
def create_user(body: UserIn, c: sqlite3.Connection = Depends(get_conn),
                admin: sqlite3.Row = Depends(require_admin)):
    username = body.username.strip().lower()
    if len(body.password) < 8:
        raise HTTPException(422, {"error": {"code": "weak_password", "message": "Use at least 8 characters."}})
    if c.execute("SELECT 1 FROM users WHERE lower(username) = ?", (username,)).fetchone():
        raise HTTPException(409, {"error": {"code": "exists", "message": "That username is taken."}})
    pw_hash, salt, n, r, p = auth.hash_password(body.password)
    cur = c.execute(
        "INSERT INTO users (username, display_name, role, pw_hash, pw_salt, pw_n, pw_r, pw_p, is_active, created_at) "
        "VALUES (?,?,?,?,?,?,?,?,1,?)",
        (username, body.display_name.strip(), body.role, pw_hash, salt, n, r, p, now_ms()),
    )
    audit(c, admin["id"], "user_create", username)
    c.commit()
    mirror.schedule()
    return {"id": cur.lastrowid, "username": username}


@app.patch("/api/users/{user_id}")
def patch_user(user_id: int, body: UserPatch, c: sqlite3.Connection = Depends(get_conn),
               admin: sqlite3.Row = Depends(require_admin)):
    row = c.execute("SELECT * FROM users WHERE id = ?", (user_id,)).fetchone()
    if row is None:
        raise HTTPException(404, {"error": {"code": "not_found", "message": "No such user."}})
    c.execute(
        "UPDATE users SET display_name = ?, role = ?, is_active = ? WHERE id = ?",
        (body.display_name or row["display_name"],
         body.role or row["role"],
         (1 if body.is_active else 0) if body.is_active is not None else row["is_active"],
         user_id),
    )
    if body.is_active is False:
        c.execute("DELETE FROM sessions WHERE user_id = ?", (user_id,))
    audit(c, admin["id"], "user_patch", row["username"])
    c.commit()
    mirror.schedule()
    return {"ok": True}


@app.post("/api/users/{user_id}/password")
def set_password(user_id: int, body: PasswordIn, c: sqlite3.Connection = Depends(get_conn),
                 user: sqlite3.Row = Depends(current_user)):
    if user["role"] != "admin" and user["id"] != user_id:
        raise HTTPException(403, {"error": {"code": "forbidden", "message": "Not allowed."}})
    if len(body.password) < 8:
        raise HTTPException(422, {"error": {"code": "weak_password", "message": "Use at least 8 characters."}})
    pw_hash, salt, n, r, p = auth.hash_password(body.password)
    c.execute("UPDATE users SET pw_hash=?, pw_salt=?, pw_n=?, pw_r=?, pw_p=? WHERE id=?",
              (pw_hash, salt, n, r, p, user_id))
    c.execute("DELETE FROM sessions WHERE user_id = ?", (user_id,))
    audit(c, user["id"], "password_set", str(user_id))
    c.commit()
    mirror.schedule()
    return {"ok": True}


@app.post("/api/trucks")
def create_truck(body: TruckIn, c: sqlite3.Connection = Depends(get_conn),
                 admin: sqlite3.Row = Depends(require_admin)):
    number = body.number.strip()
    if not number:
        raise HTTPException(422, {"error": {"code": "bad_truck", "message": "Truck number required."}})
    row = c.execute("SELECT id FROM trucks WHERE number = ?", (number,)).fetchone()
    if row:
        return {"id": row["id"], "existing": True}
    order = c.execute("SELECT COALESCE(MAX(sort_order), 0) + 1 AS o FROM trucks").fetchone()["o"]
    cur = c.execute(
        "INSERT INTO trucks (number, label, is_active, sort_order) VALUES (?,?,?,?)",
        (number, (body.label or "").strip() or None, 1 if body.is_active else 0, order),
    )
    audit(c, admin["id"], "truck_create", number)
    c.commit()
    mirror.schedule()
    return {"id": cur.lastrowid}


@app.patch("/api/trucks/{truck_id}")
def patch_truck(truck_id: int, body: TruckIn, c: sqlite3.Connection = Depends(get_conn),
                admin: sqlite3.Row = Depends(require_admin)):
    c.execute(
        "UPDATE trucks SET number = ?, label = ?, is_active = ? WHERE id = ?",
        (body.number.strip(), (body.label or "").strip() or None, 1 if body.is_active else 0, truck_id),
    )
    audit(c, admin["id"], "truck_patch", str(truck_id))
    c.commit()
    mirror.schedule()
    return {"ok": True}
