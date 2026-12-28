from __future__ import annotations

import json
import sqlite3
import time
import uuid
from contextlib import contextmanager
from pathlib import Path
from typing import Any

from .bots import BotError, BotStore, seed_bots


class TaskStore:
    def __init__(self, path: Path) -> None:
        self.path = path
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self._init_db()
        self.bots = BotStore(self._connect)

    @contextmanager
    def _connect(self):
        conn = sqlite3.connect(self.path, check_same_thread=False)
        conn.row_factory = sqlite3.Row
        try:
            conn.execute("PRAGMA foreign_keys=ON")
            conn.execute("PRAGMA busy_timeout=5000")
            with conn:
                yield conn
        finally:
            conn.close()

    def _init_db(self) -> None:
        with self._connect() as conn:
            conn.executescript(
                """
                PRAGMA journal_mode=WAL;
                CREATE TABLE IF NOT EXISTS bots (
                  id                TEXT PRIMARY KEY,
                  name              TEXT NOT NULL,
                  description       TEXT NOT NULL DEFAULT '',
                  avatar_kind       TEXT NOT NULL DEFAULT 'icon',
                  avatar_value      TEXT NOT NULL DEFAULT 'spark',
                  accent_color      TEXT NOT NULL DEFAULT '#38BDF8',
                  system_prompt     TEXT NOT NULL DEFAULT '',
                  temperature       REAL,
                  max_tokens        INTEGER,
                  model_id          TEXT,
                  tool_profile      TEXT NOT NULL DEFAULT 'all',
                  allowed_tools_json TEXT,
                  memory_mode       TEXT NOT NULL DEFAULT 'inherit',
                  starter_prompts_json TEXT NOT NULL DEFAULT '[]',
                  is_builtin        INTEGER NOT NULL DEFAULT 0,
                  sort_order        INTEGER NOT NULL DEFAULT 0,
                  created_at        REAL NOT NULL,
                  updated_at        REAL NOT NULL,
                  deleted_at        REAL
                );
                CREATE UNIQUE INDEX IF NOT EXISTS bots_name ON bots(lower(name)) WHERE deleted_at IS NULL;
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
            conn.executescript("""
                CREATE INDEX IF NOT EXISTS event_seq ON task_events(task_id,seq);
                CREATE TABLE IF NOT EXISTS task_messages (
                  id INTEGER PRIMARY KEY, task_id TEXT NOT NULL REFERENCES tasks(id),
                  turn INTEGER NOT NULL, role TEXT NOT NULL, content TEXT, reasoning TEXT,
                  tool_calls_json TEXT, tool_call_id TEXT, name TEXT, created_at REAL NOT NULL
                );
                CREATE INDEX IF NOT EXISTS history ON task_messages(task_id,id);
                CREATE TABLE IF NOT EXISTS benchmarks (
                  id TEXT PRIMARY KEY, model TEXT, backend TEXT, ctx_size INTEGER, kv_cache TEXT,
                  prompt_tokens INTEGER, gen_tokens INTEGER, runs INTEGER, avg_prompt_tok_s REAL,
                  avg_gen_tok_s REAL, avg_ttft_ms REAL, peak_temp_c REAL, ram_used_mb REAL,
                  details_json TEXT, created_at REAL
                );
            """)
            for table, columns in {
                "tasks": {
                    "bot_id": "TEXT NOT NULL DEFAULT 'astra'",
                    "incognito": "INTEGER NOT NULL DEFAULT 0",
                    "title": "TEXT",
                    "system_prompt": "TEXT",
                    "current_turn": "INTEGER DEFAULT 1",
                    "metrics_json": "TEXT",
                },
                "jobs": {"phase": "TEXT", "exit_code": "INTEGER", "target": "TEXT"},
            }.items():
                existing = {r["name"] for r in conn.execute(f"PRAGMA table_info({table})")}
                for name, kind in columns.items():
                    if name not in existing:
                        conn.execute(f"ALTER TABLE {table} ADD COLUMN {name} {kind}")
            conn.execute("CREATE INDEX IF NOT EXISTS tasks_bot ON tasks(bot_id, updated_at DESC)")
            seed_bots(conn)
            conn.execute("UPDATE tasks SET title=substr(prompt,1,80) WHERE title IS NULL")
            conn.execute("""INSERT INTO task_messages(task_id,turn,role,content,created_at)
                SELECT id,1,'user',prompt,created_at FROM tasks WHERE NOT EXISTS
                (SELECT 1 FROM task_messages WHERE task_id=tasks.id)""")
            conn.execute("""INSERT INTO task_messages(task_id,turn,role,content,created_at)
                SELECT id,1,'assistant',result,updated_at FROM tasks WHERE result IS NOT NULL AND NOT EXISTS
                (SELECT 1 FROM task_messages WHERE task_id=tasks.id AND role='assistant')""")
            conn.execute(
                """UPDATE tasks SET status='failed',error=coalesce(error,'Interrupted: daemon restarted')
                WHERE status IN ('queued','running')"""
            )
            conn.execute(
                """UPDATE jobs SET status='failed',message='Interrupted: daemon restarted'
                WHERE status IN ('queued','running')"""
            )

    def create_task(self, prompt, title=None, system_prompt=None, incognito=False, bot_id="astra"):
        task_id = str(uuid.uuid4())
        now = time.time()
        with self._connect() as conn:
            conn.execute("BEGIN IMMEDIATE")
            if not isinstance(bot_id, str) or not conn.execute(
                "SELECT 1 FROM bots WHERE id=? AND deleted_at IS NULL", (bot_id,)
            ).fetchone():
                raise BotError("unknown_bot")
            conn.execute(
                """INSERT INTO tasks(id,status,title,prompt,system_prompt,incognito,created_at,updated_at,bot_id)
                VALUES (?,'running',?,?,?,?,?,?,?)""",
                (task_id, title or prompt[:80], prompt, system_prompt, incognito, now, now, bot_id),
            )
            self._user(conn, task_id, 1, prompt)
        return task_id

    def _user(self, conn, task_id, turn, content):
        conn.execute(
            "INSERT INTO task_messages(task_id,turn,role,content,created_at) VALUES (?,?,'user',?,?)",
            (task_id, turn, content, time.time()),
        )

    def continue_task(self, task_id, content):
        with self._connect() as conn:
            row = conn.execute(
                """UPDATE tasks SET status='running',current_turn=current_turn+1,
                updated_at=?,result=NULL,error=NULL,metrics_json=NULL WHERE id=? AND status!='running'
                RETURNING current_turn""",
                (time.time(), task_id),
            ).fetchone()
            if not row:
                raise RuntimeError("Task already running")
            self._user(conn, task_id, row[0], content)
            return row[0]

    def add_message(self, task_id, turn, msg):
        with self._connect() as conn:
            conn.execute(
                """INSERT INTO task_messages(task_id,turn,role,content,reasoning,tool_calls_json,
                tool_call_id,name,created_at) VALUES (?,?,?,?,?,?,?,?,?)""",
                (
                    task_id,
                    turn,
                    msg["role"],
                    msg["content"],
                    msg.get("reasoning_content"),
                    json.dumps(msg["tool_calls"]) if msg.get("tool_calls") else None,
                    msg.get("tool_call_id"),
                    msg.get("name"),
                    time.time(),
                ),
            )

    def messages(self, task_id):
        with self._connect() as conn:
            rows = [
                dict(r)
                for r in conn.execute("SELECT * FROM task_messages WHERE task_id=? ORDER BY id", (task_id,))
            ]
        for r in rows:
            r["tool_calls"] = json.loads(r.pop("tool_calls_json") or "[]")
        return rows

    def last_seq(self, task_id):
        with self._connect() as conn:
            return conn.execute(
                "SELECT COALESCE(MAX(seq),0) FROM task_events WHERE task_id=?", (task_id,)
            ).fetchone()[0]

    def append_event(self, task_id, event_type, payload):
        seq = payload.get("seq") or self.last_seq(task_id) + 1
        with self._connect() as conn:
            if event_type == "metrics":
                conn.execute("UPDATE tasks SET metrics_json=? WHERE id=?", (json.dumps(payload), task_id))
            elif event_type in ("done", "error"):
                conn.execute(
                    "UPDATE tasks SET status=?,result=?,error=?,updated_at=? WHERE id=?",
                    (
                        payload.get("status", "failed"),
                        payload.get("answer"),
                        payload.get("message"),
                        time.time(),
                        task_id,
                    ),
                )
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
        return dict(row, incognito=bool(row["incognito"]))

    def list_tasks(self, limit=50, bot_id=None) -> list[dict[str, Any]]:
        query = """SELECT id,bot_id,title,status,current_turn,created_at,updated_at,
            substr(coalesce(result,prompt),1,160) preview FROM tasks"""
        params = []
        if bot_id is not None:
            query += " WHERE bot_id=?"
            params.append(bot_id)
        with self._connect() as conn:
            return [dict(r) for r in conn.execute(query + " ORDER BY updated_at DESC LIMIT ?", (*params, limit))]

    def events_since(self, task_id: str, after_seq: int = 0) -> list[dict[str, Any]]:
        with self._connect() as conn:
            rows = conn.execute(
                """SELECT seq,event_type,payload,e.created_at,t.bot_id FROM task_events e
                   JOIN tasks t ON t.id=e.task_id WHERE task_id=? AND seq>? ORDER BY seq""",
                (task_id, after_seq),
            ).fetchall()
        out = []
        for r in rows:
            out.append(
                {
                    "seq": r["seq"],
                    "type": r["event_type"],
                    "payload": {"bot_id": r["bot_id"], **json.loads(r["payload"])},
                    "created_at": r["created_at"],
                }
            )
        return out

    def create_job(self, kind: str, target: str | None = None) -> str:
        job_id = str(uuid.uuid4())
        now = time.time()
        with self._connect() as conn:
            conn.execute(
                "INSERT INTO jobs(id,kind,target,status,created_at,updated_at) VALUES (?,?,?,?,?,?)",
                (job_id, kind, target, "running", now, now),
            )
        return job_id

    def running_job(self, kind, target=None):
        with self._connect() as conn:
            row = conn.execute(
                "SELECT id FROM jobs WHERE status='running' AND kind=? AND target IS ? ORDER BY created_at LIMIT 1",
                (kind, target),
            ).fetchone()
        return row["id"] if row else None

    def list_jobs(self, status=None, limit=50):
        query = """SELECT id,kind,target,status,progress,message,phase,exit_code,created_at,updated_at
            FROM jobs"""
        params = []
        if status:
            query += " WHERE status=?"
            params.append(status)
        query += " ORDER BY created_at DESC LIMIT ?"
        params.append(limit)
        with self._connect() as conn:
            return [dict(r) for r in conn.execute(query, params).fetchall()]

    def update_job(self, job_id, progress, message, status=None, phase=None, exit_code=None):
        with self._connect() as conn:
            conn.execute(
                """UPDATE jobs SET progress=?,message=?,status=coalesce(?,status),
                phase=coalesce(?,phase),exit_code=?,updated_at=? WHERE id=?""",
                (progress, message, status, phase, exit_code, time.time(), job_id),
            )

    def job(self, job_id):
        with self._connect() as conn:
            return conn.execute("SELECT * FROM jobs WHERE id=?", (job_id,)).fetchone()

    def save_benchmark(self, data):
        with self._connect() as conn:
            conn.execute(
                """INSERT INTO benchmarks VALUES (:id,:model,:backend,:ctx_size,:kv_cache,:prompt_tokens,
                :gen_tokens,:count,:avg_prompt_tok_s,:avg_gen_tok_s,:avg_ttft_ms,:peak_temp_c,:ram_used_mb,:details,:created_at)""",
                {**data, **data["summary"], "count": len(data["runs"]), "details": json.dumps(data)},
            )

    def benchmarks(self, limit):
        with self._connect() as conn:
            return [
                json.loads(r[0])
                for r in conn.execute(
                    "SELECT details_json FROM benchmarks ORDER BY created_at DESC LIMIT ?", (limit,)
                )
            ]
