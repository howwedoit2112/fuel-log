"""User admin from the PC: create accounts, reset passwords, list everyone."""
from __future__ import annotations

import argparse
import getpass
import time

from . import auth, db


def _prompt_password() -> str:
    while True:
        p1 = getpass.getpass("Password (min 8 chars): ")
        if len(p1) < 8:
            print("  too short")
            continue
        p2 = getpass.getpass("Again: ")
        if p1 != p2:
            print("  they do not match")
            continue
        return p1


def cmd_create(args) -> None:
    c = db.connect()
    username = args.username.strip().lower()
    if c.execute("SELECT 1 FROM users WHERE lower(username)=?", (username,)).fetchone():
        print(f"user '{username}' already exists")
        return
    password = args.password or _prompt_password()
    h, s, n, r, p = auth.hash_password(password)
    c.execute(
        "INSERT INTO users (username, display_name, role, pw_hash, pw_salt, pw_n, pw_r, pw_p, is_active, created_at) "
        "VALUES (?,?,?,?,?,?,?,?,1,?)",
        (username, args.display or username, args.role, h, s, n, r, p, int(time.time() * 1000)),
    )
    c.commit()
    print(f"created {username} ({args.role})")


def cmd_reset(args) -> None:
    c = db.connect()
    row = c.execute("SELECT id FROM users WHERE lower(username)=?", (args.username.strip().lower(),)).fetchone()
    if not row:
        print("no such user")
        return
    password = args.password or _prompt_password()
    h, s, n, r, p = auth.hash_password(password)
    c.execute("UPDATE users SET pw_hash=?, pw_salt=?, pw_n=?, pw_r=?, pw_p=? WHERE id=?",
              (h, s, n, r, p, row["id"]))
    c.execute("DELETE FROM sessions WHERE user_id=?", (row["id"],))
    c.commit()
    print(f"password reset for {args.username} (sessions revoked)")


def cmd_list(_args) -> None:
    c = db.connect()
    rows = c.execute("SELECT id, username, display_name, role, is_active FROM users ORDER BY id").fetchall()
    if not rows:
        print("no users yet — create one: python -m app.manage create-user -u derek --role admin")
        return
    for r in rows:
        print(f"{r['id']:>3}  {r['username']:<14} {r['role']:<7} "
              f"{'active' if r['is_active'] else 'disabled':<9} {r['display_name']}")


def cmd_signup_code(args) -> None:
    c = db.connect()
    if args.rotate:
        print(db.rotate_signup_code(c))
    else:
        print(db.signup_code(c))


def main() -> None:
    db.init_db()
    ap = argparse.ArgumentParser(prog="app.manage", description="Fuel Log account admin")
    sub = ap.add_subparsers(dest="cmd", required=True)

    add = sub.add_parser("create-user", help="create an account")
    add.add_argument("-u", "--username", required=True)
    add.add_argument("-d", "--display", default=None, help="display name (defaults to username)")
    add.add_argument("-r", "--role", choices=["admin", "driver"], default="driver")
    add.add_argument("-p", "--password", default=None, help="non-interactive password (else prompts)")
    add.set_defaults(func=cmd_create)

    res = sub.add_parser("reset-password", help="reset a password and revoke sessions")
    res.add_argument("-u", "--username", required=True)
    res.add_argument("-p", "--password", default=None)
    res.set_defaults(func=cmd_reset)

    lst = sub.add_parser("list", help="list accounts")
    lst.set_defaults(func=cmd_list)

    sc = sub.add_parser("signup-code", help="print the sign-up code (--rotate to change it)")
    sc.add_argument("--rotate", action="store_true")
    sc.set_defaults(func=cmd_signup_code)

    args = ap.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
