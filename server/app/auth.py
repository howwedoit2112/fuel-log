"""Password hashing (stdlib scrypt), bearer tokens, and login throttling."""
from __future__ import annotations

import hashlib
import hmac
import os
import secrets
import sqlite3
import time

SCRYPT_N = 32768   # 2**15 — ~80 ms and 32 MB per verify on this box
SCRYPT_R = 8
SCRYPT_P = 1
KEY_LEN = 32
SALT_LEN = 16

SESSION_DAYS = 30
THROTTLE_WINDOW_MS = 15 * 60 * 1000
THROTTLE_MAX_FAILS = 5


def hash_password(password: str, n: int = SCRYPT_N, r: int = SCRYPT_R, p: int = SCRYPT_P):
    salt = os.urandom(SALT_LEN)
    dk = hashlib.scrypt(password.encode("utf-8"), salt=salt, n=n, r=r, p=p, dklen=KEY_LEN, maxmem=64 * 1024 * 1024)
    return dk.hex(), salt.hex(), n, r, p


def verify_password(password: str, pw_hash: str, pw_salt: str, n: int, r: int, p: int) -> bool:
    try:
        dk = hashlib.scrypt(
            password.encode("utf-8"), salt=bytes.fromhex(pw_salt), n=n, r=r, p=p,
            dklen=KEY_LEN, maxmem=64 * 1024 * 1024
        )
    except (ValueError, MemoryError):
        return False
    return hmac.compare_digest(dk.hex(), pw_hash)


def new_token() -> str:
    return secrets.token_urlsafe(32)


def token_hash(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def create_session(c: sqlite3.Connection, user_id: int) -> str:
    token = new_token()
    now = int(time.time() * 1000)
    c.execute(
        "INSERT INTO sessions (user_id, token_hash, created_at, expires_at, last_seen) VALUES (?,?,?,?,?)",
        (user_id, token_hash(token), now, now + SESSION_DAYS * 86_400_000, now),
    )
    c.commit()
    return token


def session_user(c: sqlite3.Connection, token: str) -> sqlite3.Row | None:
    row = c.execute(
        "SELECT s.id AS sid, s.expires_at, u.* FROM sessions s JOIN users u ON u.id = s.user_id "
        "WHERE s.token_hash = ? AND u.is_active = 1",
        (token_hash(token),),
    ).fetchone()
    if row is None:
        return None
    now = int(time.time() * 1000)
    if row["expires_at"] < now:
        c.execute("DELETE FROM sessions WHERE id = ?", (row["sid"],))
        c.commit()
        return None
    # sliding expiry, refreshed at most once an hour
    if row["expires_at"] - now < SESSION_DAYS * 86_400_000 - 3_600_000:
        c.execute(
            "UPDATE sessions SET expires_at = ?, last_seen = ? WHERE id = ?",
            (now + SESSION_DAYS * 86_400_000, now, row["sid"]),
        )
        c.commit()
    return row


def revoke_session(c: sqlite3.Connection, token: str) -> None:
    c.execute("DELETE FROM sessions WHERE token_hash = ?", (token_hash(token),))
    c.commit()


def throttled(c: sqlite3.Connection, username: str, ip: str) -> bool:
    now = int(time.time() * 1000)
    row = c.execute(
        "SELECT COUNT(*) AS n FROM login_attempts WHERE username = ? AND ts > ?",
        (username.lower(), now - THROTTLE_WINDOW_MS),
    ).fetchone()
    return row["n"] >= THROTTLE_MAX_FAILS


def record_failure(c: sqlite3.Connection, username: str, ip: str) -> None:
    now = int(time.time() * 1000)
    c.execute("INSERT INTO login_attempts (username, ip, ts) VALUES (?,?,?)", (username.lower(), ip, now))
    c.execute("DELETE FROM login_attempts WHERE ts < ?", (now - 24 * 3_600_000,))
    c.commit()


def clear_failures(c: sqlite3.Connection, username: str) -> None:
    c.execute("DELETE FROM login_attempts WHERE username = ?", (username.lower(),))
    c.commit()
