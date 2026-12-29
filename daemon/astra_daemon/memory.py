"""Local personal memories with an optional SQLite full-text index."""

import hashlib
import logging
import re
import sqlite3
import threading
import uuid
from contextlib import closing
from datetime import datetime, timezone
from pathlib import Path

from .embeddings import dequantize, passage_text, query_text, similarity

logger = logging.getLogger(__name__)

CATEGORIES = ("preference", "fact", "project", "note")
_MISSING = object()
_FIELDS = "id, category, content, tags, created_at, updated_at"


# E5 cosine scores sit in a narrow, high band, so candidates must be close to
# the best hit as well as above an absolute floor.
SEMANTIC_FLOOR = 0.78
SEMANTIC_MARGIN = 0.05
SEMANTIC_CANDIDATES = 20
INDEX_BATCH = 32
RRF_K = 60
# Common words that make OR-style keyword matching noisy during fusion.
STOPWORDS = frozenset("""
a an and are as at be but by can could do does for from have how i in is it me my of on or
our should so that the this to was we what when where which who why will with would you your
about bitte das der den dem des die ein eine einen er es für ich im ist ja mein meine meinen
mir mich mit nicht sie und was wann wie wir wo zu auf aus bei von
""".split())


def fuse(keyword: list[str], semantic: list[str]) -> list[str]:
    """Reciprocal rank fusion of keyword and semantic rankings."""
    scores: dict[str, float] = {}
    for ranking in (keyword, semantic):
        for rank, key in enumerate(ranking):
            scores[key] = scores.get(key, 0.0) + 1.0 / (RRF_K + rank + 1)
    return sorted(scores, key=lambda key: -scores[key])


def _fingerprint(model_id: str, text: str) -> str:
    return hashlib.sha256(f"{model_id}\0{text}".encode()).hexdigest()[:32]


class MemoryStore:
    def __init__(self, path: Path, *, force_fallback=False, embedder=None):
        self.embedder = embedder
        self._index_lock = threading.Lock()
        self._generation = 0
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
            db.execute("""CREATE TABLE IF NOT EXISTS memory_embeddings (
                id TEXT PRIMARY KEY, fingerprint TEXT NOT NULL, vector BLOB NOT NULL)""")
            # Older daemons delete memories without removing their vectors.
            db.execute("DELETE FROM memory_embeddings WHERE id NOT IN (SELECT id FROM memories)")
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
                db.execute("DELETE FROM memory_embeddings WHERE id=?", (memory_id,))
            return {"deleted": bool(row), "id": memory_id}

    def clear_embeddings(self):
        with self._index_lock, closing(self.connect()) as db, db:
            self._generation += 1
            db.execute("DELETE FROM memory_embeddings")

    def embedding_counts(self):
        with closing(self.connect()) as db:
            total = db.execute("SELECT count(*) FROM memories").fetchone()[0]
            if self.embedder is None or not self.embedder.enabled:
                return 0, total
            rows = db.execute("""SELECT content, tags, fingerprint FROM memories
                                 JOIN memory_embeddings ON memory_embeddings.id=memories.id""").fetchall()
        model_id = self.embedder.model_id
        indexed = sum(1 for row in rows if row["fingerprint"] == _fingerprint(
            model_id, passage_text(row["content"], row["tags"])))
        return indexed, total

    _VECTORS = """SELECT memories.id, content, tags, fingerprint, vector FROM memories
                  LEFT JOIN memory_embeddings ON memory_embeddings.id=memories.id
                  ORDER BY updated_at DESC"""

    def _vectors(self, embedder, *, index_limit=INDEX_BATCH):
        with closing(self.connect()) as db:
            rows = db.execute(self._VECTORS).fetchall()
        vectors, pending = {}, []
        for row in rows:
            text = passage_text(row["content"], row["tags"])
            fingerprint = _fingerprint(embedder.model_id, text)
            if row["fingerprint"] == fingerprint:
                vectors[row["id"]] = dequantize(row["vector"])
            elif len(pending) < index_limit:
                pending.append((row["id"], fingerprint, text))
        return vectors, pending

    def _store_vectors(self, entries, generation):
        with self._index_lock, closing(self.connect()) as db, db:
            if generation != self._generation:
                return False
            for key, fingerprint, blob in entries:
                db.execute("""INSERT OR REPLACE INTO memory_embeddings(id,fingerprint,vector)
                              SELECT ?,?,? WHERE EXISTS (SELECT 1 FROM memories WHERE id=?)""",
                           (key, fingerprint, blob, key))
        return True

    def index_all(self):
        embedder = self.embedder
        while embedder is not None and embedder.available:
            generation = self._generation
            _, pending = self._vectors(embedder)
            if not pending:
                return
            blobs = embedder.embed([text for _, _, text in pending])
            if not self._store_vectors(((k, fp, b) for (k, fp, _), b in zip(pending, blobs)), generation):
                return

    def _semantic(self, query):
        embedder = self.embedder
        if embedder is None or not embedder.available:
            return None
        try:
            generation = self._generation
            vectors, pending = self._vectors(embedder)
            if not vectors and not pending:
                return None
            blobs = embedder.embed([query_text(query)] + [text for _, _, text in pending])
            entries = [(key, fp, blob) for (key, fp, _), blob in zip(pending, blobs[1:])]
            if entries:
                if not self._store_vectors(entries, generation):
                    return None
                vectors.update((key, dequantize(blob)) for key, _, blob in entries)
            target = dequantize(blobs[0])
            scored = sorted(((similarity(target, vector), key) for key, vector in vectors.items()), reverse=True)
        except Exception as exc:  # noqa: BLE001 - keyword search must keep working
            logger.info("Semantic memory search skipped: %s", exc)
            return None
        cutoff = max(SEMANTIC_FLOOR, scored[0][0] - SEMANTIC_MARGIN)
        return [key for score, key in scored[:SEMANTIC_CANDIDATES] if score >= cutoff]

    def search(self, query, limit=5):
        page = self._keyword_search(query, limit)
        if self.embedder is None or not self.embedder.available or not re.search(r"[^\W_]", query[:16000]):
            return page
        semantic = self._semantic(query)
        if semantic is None:
            return page
        tokens = re.findall(r"[^\W_]+", query[:16000])
        words = [w for w in tokens if len(tokens) == 1 or
                 (w.casefold() not in STOPWORDS and (len(w) > 1 or w.isdigit() or not w.isascii()))]
        keyword = self._keyword_search(" ".join(words), 500) if words else {"items": [], "total": 0}
        rows = {item["id"]: item for item in keyword["items"]}
        missing = [key for key in semantic if key not in rows]
        if missing:
            with closing(self.connect()) as db:
                marks = ",".join("?" * len(missing))
                for row in db.execute(f"SELECT {_FIELDS} FROM memories WHERE id IN ({marks})", missing):
                    rows[row["id"]] = dict(row)
        order = fuse([item["id"] for item in keyword["items"]], [key for key in semantic if key in rows])
        total = keyword["total"] + sum(1 for key in missing if key in rows)
        return {"items": [rows[key] for key in order[:limit]], "total": total, "semantic": True}

    def _keyword_search(self, query, limit=5):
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
