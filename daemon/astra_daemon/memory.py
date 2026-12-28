"""Local personal memories with an optional SQLite full-text index."""

import re
import sqlite3
import uuid
from contextlib import closing
from datetime import datetime, timezone
from pathlib import Path

CATEGORIES = ("preference", "fact", "project", "note")
_MISSING = object()
_FIELDS = "id, category, content, tags, created_at, updated_at"


class MemoryStore:
    def __init__(self, path: Path, *, force_fallback=False):
        self.path = Path(path)
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self.fts = False
        with closing(self.connect()) as db, db:
            db.execute("BEGIN IMMEDIATE")
            db.execute("""CREATE TABLE IF NOT EXISTS memories (
                id TEXT PRIMARY KEY, normalized TEXT UNIQUE NOT NULL,
                category TEXT NOT NULL CHECK(category IN ('preference','fact','project','note')),
                content TEXT NOT NULL, tags TEXT NOT NULL,
                created_at TEXT NOT NULL, updated_at TEXT NOT NULL)""")
            if force_fallback:
                return
            try:
                db.execute("CREATE VIRTUAL TABLE IF NOT EXISTS memory_fts USING fts5(content, tags, category)")
                # IF NOT EXISTS can succeed for an existing index even if its module is missing.
                db.execute("SELECT rowid FROM memory_fts LIMIT 0")
                # Rebuild after a session on SQLite without FTS5 support.
                if db.execute("PRAGMA user_version").fetchone()[0] == 0:
                    db.execute("DELETE FROM memory_fts")
                    db.execute("INSERT INTO memory_fts(rowid,content,tags,category) SELECT rowid,content,tags,category FROM memories")
                    db.execute("PRAGMA user_version=1")
                self.fts = True
            except sqlite3.OperationalError as exc:
                if "no such module: fts5" not in str(exc):
                    raise

    def connect(self):
        db = sqlite3.connect(self.path)
        db.row_factory = sqlite3.Row
        return db

    def _index(self, db, rowid):
        if not self.fts:
            db.execute("PRAGMA user_version=0")
            return
        db.execute("DELETE FROM memory_fts WHERE rowid=?", (rowid,))
        db.execute("""INSERT INTO memory_fts(rowid,content,tags,category)
                      SELECT rowid,content,tags,category FROM memories WHERE rowid=?""", (rowid,))

    def save(self, content, category=_MISSING, tags=_MISSING):
        if not isinstance(content, str) or not 1 <= len(content.strip()) <= 500:
            raise ValueError("content must contain 1 to 500 characters")
        content = content.strip()
        key = " ".join(content.casefold().split())
        if category is not _MISSING and category not in CATEGORIES:
            raise ValueError("category must be preference, fact, project or note")
        if tags is not _MISSING:
            if isinstance(tags, list) and all(isinstance(t, str) for t in tags):
                tags = ",".join(tags)
            if not isinstance(tags, str) or len(tags) > 500:
                raise ValueError("tags must be text or a list of strings (500 characters maximum)")
            tags = ", ".join(dict.fromkeys(t.strip().casefold() for t in tags.split(",") if t.strip()))
        with closing(self.connect()) as db, db:
            db.execute("BEGIN IMMEDIATE")
            old = db.execute("SELECT * FROM memories WHERE normalized=?", (key,)).fetchone()
            now = datetime.now(timezone.utc).isoformat()
            if category is _MISSING:
                category = old["category"] if old else "fact"
            if tags is _MISSING:
                tags = old["tags"] if old else ""
            row = db.execute(f"""INSERT INTO memories(id,normalized,content,category,tags,created_at,updated_at)
                VALUES (?,?,?,?,?,?,?) ON CONFLICT(normalized) DO UPDATE SET
                category=excluded.category,tags=excluded.tags,updated_at=excluded.updated_at
                RETURNING rowid,{_FIELDS}""", (uuid.uuid4().hex, key, content, category, tags, now, now)).fetchone()
            item = dict(row)
            self._index(db, item.pop("rowid"))
            return dict(item, deduplicated=old is not None)

    def forget(self, memory_id):
        if not isinstance(memory_id, str) or not memory_id.strip():
            raise ValueError("memory_id must be a non-empty string")
        with closing(self.connect()) as db, db:
            row = db.execute("DELETE FROM memories WHERE id=? RETURNING rowid", (memory_id,)).fetchone()
            if row:
                self._index(db, row[0])
            return {"deleted": bool(row), "id": memory_id}

    def search(self, query, limit=5):
        if not isinstance(query, str) or type(limit) is not int or not 1 <= limit <= 500:
            raise ValueError("query must be text and limit an integer from 1 to 500")
        # Only quoted literal words reach MATCH. Bound expression complexity for long prompts.
        words = list(dict.fromkeys(re.findall(r"[^\W_]+", query[:16000])))[:64]
        source = "memories"
        order = "updated_at DESC"
        args = []
        if query.strip() and not words:
            return {"items": [], "total": 0}
        if words and self.fts:
            source += " JOIN memory_fts ON memories.rowid=memory_fts.rowid WHERE memory_fts MATCH ?"
            args = [" OR ".join(f'"{word}"' for word in words)]
            order = "rank, " + order
        elif words:
            source += " WHERE " + " OR ".join(["(content || ' ' || tags || ' ' || category) LIKE ?"] * len(words))
            args = [f"%{word}%" for word in words]
        fields = ", ".join("memories." + name for name in _FIELDS.split(", "))
        with closing(self.connect()) as db:
            db.execute("BEGIN")
            total = db.execute(f"SELECT count(*) FROM {source}", args).fetchone()[0]
            rows = db.execute(f"SELECT {fields} FROM {source} ORDER BY {order} LIMIT ?", [*args, limit])
            return {"items": [dict(row) for row in rows], "total": total}
