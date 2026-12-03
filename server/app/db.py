"""SQLite schema + helpers. One file, WAL, integer thousandths for gallons."""
from __future__ import annotations

import os
import secrets
import sqlite3
from pathlib import Path

DEFAULT_DB = Path(__file__).resolve().parent.parent / "data" / "fuel.db"

SCHEMA = """
CREATE TABLE IF NOT EXISTS users (
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    username     TEXT NOT NULL UNIQUE,
    display_name TEXT NOT NULL,
    role         TEXT NOT NULL DEFAULT 'driver',   -- 'admin' | 'driver'
    pw_hash      TEXT NOT NULL,
    pw_salt      TEXT NOT NULL,
    pw_n         INTEGER NOT NULL,
    pw_r         INTEGER NOT NULL,
    pw_p         INTEGER NOT NULL,
    is_active    INTEGER NOT NULL DEFAULT 1,
    created_at   INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS sessions (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id    INTEGER NOT NULL REFERENCES users(id),
    token_hash TEXT NOT NULL UNIQUE,
    created_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL,
    last_seen  INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS trucks (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    number     TEXT NOT NULL UNIQUE,
    label      TEXT,
    is_active  INTEGER NOT NULL DEFAULT 1,
    sort_order INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS entries (
    id             INTEGER PRIMARY KEY AUTOINCREMENT,
    client_uuid    TEXT UNIQUE,                     -- idempotency for offline retries
    user_id        INTEGER NOT NULL REFERENCES users(id),
    truck_id       INTEGER NOT NULL REFERENCES trucks(id),
    truck_number   TEXT NOT NULL,
    gallons_milli  INTEGER NOT NULL,
    mileage        INTEGER NOT NULL,
    is_full        INTEGER NOT NULL DEFAULT 1,
    odometer_reset INTEGER NOT NULL DEFAULT 0,
    note           TEXT,
    logged_at      INTEGER NOT NULL,
    created_at     INTEGER NOT NULL,
    updated_at     INTEGER,
    edited         INTEGER NOT NULL DEFAULT 0,
    deleted_at     INTEGER
);

CREATE INDEX IF NOT EXISTS idx_entries_truck_mileage ON entries(truck_id, mileage);
CREATE INDEX IF NOT EXISTS idx_entries_logged ON entries(logged_at);
CREATE INDEX IF NOT EXISTS idx_sessions_token ON sessions(token_hash);

CREATE TABLE IF NOT EXISTS login_attempts (
    username TEXT NOT NULL,
    ip       TEXT NOT NULL,
    ts       INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS audit_log (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    actor_user_id INTEGER,
    action        TEXT NOT NULL,
    target        TEXT,
    detail        TEXT,
    ts            INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS meta (
    key   TEXT PRIMARY KEY,
    value TEXT NOT NULL
);
"""


def db_path() -> Path:
    return Path(os.environ.get("FUEL_DB", str(DEFAULT_DB)))


def connect() -> sqlite3.Connection:
    path = db_path()
    path.parent.mkdir(parents=True, exist_ok=True)
    c = sqlite3.connect(str(path), check_same_thread=False)
    c.row_factory = sqlite3.Row
    c.execute("PRAGMA journal_mode=WAL")
    c.execute("PRAGMA foreign_keys=ON")
    return c


def init_db() -> None:
    with connect() as c:
        c.executescript(SCHEMA)
        seed_signup_code(c)


def signup_code(c: sqlite3.Connection) -> str:
    row = c.execute("SELECT value FROM meta WHERE key = 'signup_code'").fetchone()
    return row["value"] if row else ""


def seed_signup_code(c: sqlite3.Connection) -> str:
    existing = signup_code(c)
    if existing:
        return existing
    code = secrets.token_urlsafe(9)
    c.execute("INSERT INTO meta (key, value) VALUES ('signup_code', ?)", (code,))
    c.commit()
    return code


def rotate_signup_code(c: sqlite3.Connection) -> str:
    code = secrets.token_urlsafe(9)
    c.execute("INSERT INTO meta (key, value) VALUES ('signup_code', ?) "
              "ON CONFLICT(key) DO UPDATE SET value = excluded.value", (code,))
    c.commit()
    return code
