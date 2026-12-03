"""Mirror the database to the NAS from the server side.

The phone can't reach 192.168.50.28 over SMB from cellular (and shouldn't try) — the server
is on the LAN and already has write access to the share, so it owns the mirror.
"""
from __future__ import annotations

import json
import os
import shutil
import threading
import time
from pathlib import Path

from . import db, logic

DEFAULT_DEST = r"\\192.168.50.28\AI\fuel-log"
MAX_BACKUPS = 30


class Mirror:
    def __init__(self, dest: str | None = None) -> None:
        self.dest = Path(dest or os.environ.get("FUEL_NAS_DIR", DEFAULT_DEST))
        self.enabled = os.environ.get("FUEL_MIRROR", "on").strip().lower() != "off"
        self._lock = threading.Lock()
        self._dirty = threading.Event()
        self._thread: threading.Thread | None = None
        self.last_status: str = "never run"

    # ---------------------------------------------------------------- public

    def schedule(self) -> None:
        """Fire-and-forget: coalesces bursts of changes into one write."""
        if not self.enabled:
            return
        self._dirty.set()
        with self._lock:
            if self._thread is None or not self._thread.is_alive():
                self._thread = threading.Thread(target=self._worker, name="nas-mirror", daemon=True)
                self._thread.start()

    def write_now(self) -> str:
        """Synchronous write; raises on failure. Returns a short status string."""
        with db.connect() as c:
            entries = logic.entry_views(c, include_deleted=True)
            trucks = [dict(r) for r in c.execute(
                "SELECT id, number, label, is_active, sort_order FROM trucks ORDER BY sort_order, number"
            )]
            users = [dict(r) for r in c.execute(
                "SELECT id, username, display_name, role, is_active FROM users ORDER BY display_name"
            )]
            csv_body = logic.csv_export(c, 0, 2**62)

        payload = {
            "app": "fuel-log",
            "schema": 1,
            "exported_at": int(time.time() * 1000),
            "exported_at_iso": time.strftime("%Y-%m-%d %H:%M:%S"),
            "trucks": trucks,
            "users": users,
            "entries": entries,
        }
        text = json.dumps(payload, indent=2, default=str)

        self.dest.mkdir(parents=True, exist_ok=True)
        backup_dir = self.dest / "backup"
        backup_dir.mkdir(parents=True, exist_ok=True)

        self._atomic_write(self.dest / "fuel-log.json", text)
        self._atomic_write(self.dest / "fuel-log.csv", csv_body)

        stamp = time.strftime("%Y-%m-%d_%H-%M-%S")
        self._atomic_write(backup_dir / f"fuel-log-{stamp}.json", text)
        self._prune(backup_dir)

        live = sum(1 for e in entries if e.get("deleted_at") is None)
        self.last_status = f"{live} fills -> {self.dest} at {time.strftime('%H:%M:%S')}"
        return self.last_status

    # --------------------------------------------------------------- private

    def _worker(self) -> None:
        while self._dirty.is_set():
            self._dirty.clear()
            try:
                self.write_now()
            except Exception as exc:  # noqa: BLE001 - the API must never fail because of the NAS
                self.last_status = f"mirror failed: {exc}"
                print(f"[nas] mirror failed: {exc}", flush=True)
            time.sleep(0.3)

    @staticmethod
    def _atomic_write(path: Path, text: str) -> None:
        tmp = path.with_suffix(path.suffix + ".tmp")
        tmp.write_text(text, encoding="utf-8")
        os.replace(tmp, path)

    @staticmethod
    def _prune(backup_dir: Path) -> None:
        files = sorted(p for p in backup_dir.glob("fuel-log-*.json"))
        for old in files[:-MAX_BACKUPS]:
            try:
                old.unlink()
            except OSError:
                pass


mirror = Mirror()
