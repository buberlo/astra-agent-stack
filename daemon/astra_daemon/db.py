from __future__ import annotations

import json
import sqlite3
import time
import uuid
from pathlib import Path
from typing import Any


class TaskStore:
    def __init__(self, path: Path) -> None:
        self.path = path
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self._init_db()

    def _connect(self) -> sqlite3.Connection:
        conn = sqlite3.connect(self.path, check_same_thread=False)
        conn.row_factory = sqlite3.Row
        return conn

    def _init_db(self) -> None:
        with self._connect() as conn:
            conn.executescript(
                """
                CREATE TABLE IF NOT EXISTS tasks (
                  id TEXT PRIMARY KEY,
                  status TEXT NOT NULL,
                  prompt TEXT NOT NULL,
                  created_at REAL NOT NULL,
                  updated_at REAL NOT NULL,
                  result TEXT,
                  error TEXT
                );
                CREATE TABLE IF NOT EXISTS task_events (
                  id INTEGER PRIMARY KEY AUTOINCREMENT,
                  task_id TEXT NOT NULL,
                  seq INTEGER NOT NULL,
                  event_type TEXT NOT NULL,
                  payload TEXT NOT NULL,
                  created_at REAL NOT NULL,
                  FOREIGN KEY(task_id) REFERENCES tasks(id)
                );
                CREATE TABLE IF NOT EXISTS jobs (
                  id TEXT PRIMARY KEY,
                  kind TEXT NOT NULL,
                  status TEXT NOT NULL,
                  created_at REAL NOT NULL,
                  updated_at REAL NOT NULL,
                  progress REAL DEFAULT 0,
                  message TEXT DEFAULT ''
                );
                """
            )

    def create_task(self, prompt: str) -> str:
        task_id = str(uuid.uuid4())
        now = time.time()
        with self._connect() as conn:
            conn.execute(
                "INSERT INTO tasks(id,status,prompt,created_at,updated_at) VALUES (?,?,?,?,?)",
                (task_id, "queued", prompt, now, now),
            )
        return task_id

    def update_task_status(self, task_id: str, status: str, result: str | None = None, error: str | None = None) -> None:
        now = time.time()
        with self._connect() as conn:
            conn.execute(
                "UPDATE tasks SET status=?, updated_at=?, result=COALESCE(?, result), error=COALESCE(?, error) WHERE id=?",
                (status, now, result, error, task_id),
            )

    def append_event(self, task_id: str, event_type: str, payload: dict[str, Any]) -> int:
        with self._connect() as conn:
            row = conn.execute(
                "SELECT COALESCE(MAX(seq),0) FROM task_events WHERE task_id=?",
                (task_id,),
            ).fetchone()
            seq = int(row[0]) + 1
            conn.execute(
                "INSERT INTO task_events(task_id,seq,event_type,payload,created_at) VALUES (?,?,?,?,?)",
                (task_id, seq, event_type, json.dumps(payload), time.time()),
            )
        return seq

    def get_task(self, task_id: str) -> dict[str, Any] | None:
        with self._connect() as conn:
            row = conn.execute("SELECT * FROM tasks WHERE id=?", (task_id,)).fetchone()
        if not row:
            return None
        return dict(row)

    def list_tasks(self) -> list[dict[str, Any]]:
        with self._connect() as conn:
            rows = conn.execute("SELECT * FROM tasks ORDER BY created_at DESC").fetchall()
        return [dict(r) for r in rows]

    def events_since(self, task_id: str, after_seq: int = 0) -> list[dict[str, Any]]:
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT seq,event_type,payload,created_at FROM task_events WHERE task_id=? AND seq>? ORDER BY seq",
                (task_id, after_seq),
            ).fetchall()
        out = []
        for r in rows:
            out.append(
                {
                    "seq": r["seq"],
                    "type": r["event_type"],
                    "payload": json.loads(r["payload"]),
                    "created_at": r["created_at"],
                }
            )
        return out

    def create_job(self, kind: str) -> str:
        job_id = str(uuid.uuid4())
        now = time.time()
        with self._connect() as conn:
            conn.execute(
                "INSERT INTO jobs(id,kind,status,created_at,updated_at) VALUES (?,?,?,?,?)",
                (job_id, kind, "running", now, now),
            )
        return job_id

    def update_job(self, job_id: str, progress: float, message: str, status: str | None = None) -> None:
        now = time.time()
        with self._connect() as conn:
            if status:
                conn.execute(
                    "UPDATE jobs SET progress=?, message=?, status=?, updated_at=? WHERE id=?",
                    (progress, message, status, now, job_id),
                )
            else:
                conn.execute(
                    "UPDATE jobs SET progress=?, message=?, updated_at=? WHERE id=?",
                    (progress, message, now, job_id),
                )