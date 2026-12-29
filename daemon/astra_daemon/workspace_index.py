"""Opt-in workspace retrieval. One incremental writer, bounded streaming reads."""

import heapq
import logging
import os
import re
import sqlite3
import stat
import threading
import time
from pathlib import Path

from .embeddings import dequantize, passage_text, query_text, similarity
from .memory import SEMANTIC_CANDIDATES, SEMANTIC_FLOOR, SEMANTIC_MARGIN, fuse

logger = logging.getLogger(__name__)
MAX_SIZE = 256 * 1024
MAX_FILES = 2000
MAX_CHUNKS = 10000
CHUNK_SIZE = 700
STRIDE = CHUNK_SIZE - 120
SKIP = set("""build dist out node_modules target __pycache__ venv vendor coverage
    bin obj generated cache temp tmp packages keys secrets""".split())
SECRET = re.compile(r"(^|[._-])(env|id_rsa|id_ed25519|id_dsa|id_ecdsa|credentials?|secrets?|"
                    r"passwords?|tokens?|keys?|private|keystore|local[.]properties|google-services|service[-_]account)([._-]|$)")
EXCLUDED = (".pem", ".p12", ".pfx", ".jks", ".der", ".crt", ".kdbx", ".gpg", ".asc",
            ".apk", ".jar", ".zip", ".db", ".sqlite", ".so", ".class", ".pyc", ".bin")


def chunks(text):
    """Yield inclusive line ranges. A trailing newline belongs to the preceding line."""
    start, line = 0, 1
    while start < len(text):
        part = text[start:start + CHUNK_SIZE]
        if part.strip():
            yield line, line + part[:-1].count("\n"), part
        if start + len(part) == len(text):
            break
        line += part.count("\n", 0, STRIDE)
        start += STRIDE


def eligible(name):
    return not name.startswith(".") and not SECRET.search(name.lower())


def scan(root, cancel):
    # fwalk and relative opens avoid following swapped directory/file symlinks.
    root.mkdir(parents=True, exist_ok=True)
    for folder, dirs, names, fd in os.fwalk(root):
        if cancel.is_set():
            return
        relative = Path(folder).relative_to(root)
        dirs[:] = sorted(d for d in dirs if eligible(d) and d.lower() not in SKIP) if len(relative.parts) < 32 else []
        for name in sorted(names):
            if cancel.is_set():
                return
            if not eligible(name) or name.lower().endswith(EXCLUDED):
                continue
            try:
                info = os.stat(name, dir_fd=fd, follow_symlinks=False)
                if stat.S_ISREG(info.st_mode) and 0 < info.st_size <= MAX_SIZE:
                    path = str(relative / name)
                    path.encode()  # Skip surrogate escapes that SQLite cannot store.
                    yield path, fd, name, (info.st_mtime_ns, info.st_size)
            except (OSError, UnicodeError):
                continue


def read_chunks(fd, name):
    try:
        handle = os.open(name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=fd)
        with os.fdopen(handle, "rb") as stream:
            raw = stream.read(MAX_SIZE + 1)
        if len(raw) > MAX_SIZE or re.search(rb"[\x00-\x08\x0e-\x1f]", raw):
            return []
        text = raw.decode("utf-8-sig").replace("\r\n", "\n").replace("\r", "\n")
        if re.search(r"-----BEGIN [^-]*PRIVATE KEY-----", text):
            return []
        return list(chunks(text))
    except (OSError, UnicodeError):
        return []


class WorkspaceIndex:
    def __init__(self, cfg, embedder):
        self.root = cfg.workspace_dir.resolve()
        self.home = cfg.astra_home.resolve()
        self.embedder = embedder
        self.lock = threading.Lock()
        self.cancel = threading.Event()
        self.thread = None
        self._rerun = False
        self.vector_epoch = 0
        cfg.data_dir.mkdir(parents=True, exist_ok=True)
        self.db = db = sqlite3.connect(cfg.data_dir / "workspace.db", check_same_thread=False)
        # A Python build without FTS5 must still be able to run the daemon.
        try:
            db.execute("CREATE VIRTUAL TABLE IF NOT EXISTS ft USING fts5(body)")
            db.execute("SELECT rowid FROM ft LIMIT 0")
        except sqlite3.OperationalError as exc:
            if "no such module: fts5" not in str(exc):
                raise
            self.state, self.error = "error", "Workspace search requires SQLite FTS5"
            self.enabled = False
            self.counts = dict(files=0, chunks=0, embedded_chunks=0, last_indexed=None, duration_ms=None)
            db.close()
            self.db = None
            return
        db.executescript("""
            PRAGMA foreign_keys=ON;
            PRAGMA secure_delete=ON;
            CREATE TABLE IF NOT EXISTS settings(root TEXT, last_indexed INTEGER, duration_ms INTEGER);
            CREATE TABLE IF NOT EXISTS files(path TEXT PRIMARY KEY, mtime INTEGER, size INTEGER);
            CREATE TABLE IF NOT EXISTS chunks(
                id INTEGER PRIMARY KEY, path TEXT REFERENCES files ON DELETE CASCADE,
                first INTEGER, last INTEGER, vector BLOB);
            CREATE INDEX IF NOT EXISTS by_path ON chunks(path);
            CREATE TRIGGER IF NOT EXISTS remove_text AFTER DELETE ON chunks BEGIN
                DELETE FROM ft WHERE rowid=old.id;
            END;
        """)
        row = db.execute("SELECT * FROM settings").fetchone()
        self.enabled = bool(row and row[0] == str(self.root))
        self.state = "idle" if self.enabled else "disabled"
        self.error = None
        if row and not self.enabled:
            self.toggle(False)
        elif not embedder.enabled:
            self.clear_vectors()
        self._refresh()

    def _refresh(self):
        files = self.db.execute("SELECT count(*) FROM files").fetchone()[0]
        total, embedded = self.db.execute("SELECT count(*), count(vector) FROM chunks").fetchone()
        last, duration = self.db.execute("SELECT last_indexed,duration_ms FROM settings").fetchone() or (None, None)
        self.counts = dict(files=files, chunks=total, embedded_chunks=embedded,
                           last_indexed=last, duration_ms=duration)

    def status(self):
        with self.lock:
            return dict(self.counts, enabled=self.enabled, state=self.state, error=self.error)

    def toggle(self, enabled):
        with self.lock:
            if self.db is None:
                raise ValueError(self.error or "Workspace index is closed")
            if not enabled:
                self.cancel.set()
                self.enabled = False
                with self.db:
                    self.db.execute("DELETE FROM settings")
                    self.db.execute("DELETE FROM files")
                    self.db.execute("INSERT INTO ft(ft) VALUES('optimize')")
                self.state, self.error = "disabled", None
                self._refresh()
                return
            if not self.enabled:
                with self.db:
                    self.db.execute("INSERT INTO settings(root) VALUES(?)", (str(self.root),))
                self.cancel = threading.Event()
                self.enabled = True
            self._start_locked()

    def clear_vectors(self):
        with self.lock:
            if self.db is None:
                return
            self.vector_epoch += 1
            with self.db:
                self.db.execute("UPDATE chunks SET vector=NULL WHERE vector IS NOT NULL")
            self._refresh()

    def start(self):
        with self.lock:
            self._start_locked()

    def _start_locked(self):
        if not self.enabled:
            return
        if self.state == "indexing":
            self._rerun = True
            return
        self._rerun = False
        self.state, self.error = "indexing", None
        self.thread = threading.Thread(target=self._run, args=(self.cancel,), daemon=True)
        self.thread.start()

    def close(self):
        with self.lock:
            self.cancel.set()
            self.enabled = False
            thread = self.thread
            if self.db is not None:
                self.db.close()
                self.db = None
                self.state = "disabled"
        if thread is not None:
            thread.join()

    def _run(self, cancel):
        while not cancel.is_set():
            error = None
            try:
                self._run_pass(cancel)
            except Exception as exc:
                if cancel.is_set():
                    return
                logger.exception("Workspace indexing failed")
                error = str(exc) or type(exc).__name__
            with self.lock:
                if cancel.is_set():
                    return
                if not self._rerun:
                    self.state, self.error = ("error" if error else "idle"), error
                    return
                self._rerun = False

    def _run_pass(self, cancel):
        started = time.monotonic()
        if self.root.is_relative_to(self.home) or self.home.is_relative_to(self.root):
            raise PermissionError("Workspace and daemon home must be separate")
        self._index(cancel)
        self._backfill(cancel)
        with self.lock:
            if cancel.is_set():
                return
            with self.db:
                self.db.execute("UPDATE settings SET last_indexed=?,duration_ms=?",
                                (int(time.time()), round((time.monotonic() - started) * 1000)))
            self._refresh()

    def _index(self, cancel):
        with self.lock:
            if cancel.is_set():
                return
            old = {p: (m, s, n) for p, m, s, n in self.db.execute(
                "SELECT path,mtime,size,count(*) FROM files JOIN chunks USING(path) GROUP BY path")}
        seen = set()
        remaining = MAX_CHUNKS
        for path, fd, name, stamp in scan(self.root, cancel):
            if len(seen) >= MAX_FILES or not remaining:
                break
            previous = old.get(path)
            unchanged = previous and stamp == previous[:2]
            parts = None if unchanged else read_chunks(fd, name)
            count = previous[2] if unchanged else len(parts)
            if not count or count > remaining:
                continue
            if parts is not None:
                with self.lock:
                    if cancel.is_set():
                        return
                    with self.db:
                        self.db.execute("DELETE FROM files WHERE path=?", (path,))
                        self.db.execute("INSERT INTO files VALUES(?,?,?)", (path, *stamp))
                        for first, last, body in parts:
                            key = self.db.execute("INSERT INTO chunks(path,first,last) VALUES(?,?,?)",
                                                  (path, first, last)).lastrowid
                            self.db.execute("INSERT INTO ft(rowid,body) VALUES(?,?)", (key, body))
            remaining -= count
            seen.add(path)
        with self.lock:
            if cancel.is_set():
                return
            with self.db:
                self.db.executemany("DELETE FROM files WHERE path=?", [(p,) for p in old.keys() - seen])
            self._refresh()

    def _backfill(self, cancel):
        cursor = 0
        while not cancel.is_set() and self.embedder.available:
            with self.lock:
                if cancel.is_set():
                    return
                epoch = self.vector_epoch
                rows = self.db.execute("""SELECT id,body FROM chunks JOIN ft ON ft.rowid=id
                    WHERE id>? AND vector IS NULL ORDER BY id LIMIT 8""", (cursor,)).fetchall()
            if not rows:
                return
            try:
                blobs = self.embedder.embed([passage_text(body) for _, body in rows])
            except Exception as exc:
                logger.info("Workspace embedding deferred: %s", exc)
                return
            with self.lock:
                if cancel.is_set() or epoch != self.vector_epoch or not self.embedder.available:
                    return
                with self.db:
                    self.db.executemany("UPDATE chunks SET vector=? WHERE id=?",
                                        [(blob, row[0]) for blob, row in zip(blobs, rows)])
                cursor = rows[-1][0]
                self.counts = dict(self.counts, embedded_chunks=self.counts["embedded_chunks"] + len(blobs))

    def search(self, query, top_k=3, glob="*"):
        if not isinstance(query, str) or not query.strip() or type(top_k) != int or not 1 <= top_k <= 5:
            raise ValueError("Provide a query and integer top_k from 1 to 5")
        if not isinstance(glob, str) or len(glob) > 256:
            raise ValueError("Invalid path glob")
        words = re.findall(r"[^\W_]+", query[:800])[:32]
        with self.lock:
            if not self.enabled:
                raise ValueError("Workspace indexing is disabled")
            cancel, epoch = self.cancel, self.vector_epoch
            available = self.embedder.available
            use_vectors = available and self.counts["embedded_chunks"]
            pending = self.counts["embedded_chunks"] < self.counts["chunks"]
            # Search can retry deferred batches, but must never queue another pass.
            if words and available and pending and self.state != "indexing":
                self._start_locked()
        target = None
        if use_vectors and words:
            try:
                target = dequantize(self.embedder.embed([query_text(query)])[0])
            except Exception as exc:
                logger.info("Workspace semantic search skipped: %s", exc)
        with self.lock:
            if cancel.is_set() or not self.enabled:
                raise ValueError("Workspace indexing is disabled")
            if not words:
                return {"items": []}
            match = " OR ".join(f'"{w}"' for w in words)
            keyword = [r[0] for r in self.db.execute("""SELECT id FROM ft JOIN chunks ON ft.rowid=id
                WHERE ft MATCH ? AND path GLOB ? ORDER BY rank LIMIT 30""", (match, glob))]
            semantic = []
            if target is not None and epoch == self.vector_epoch:
                rows = self.db.execute("SELECT id,vector FROM chunks WHERE vector IS NOT NULL AND path GLOB ?", (glob,))
                best = heapq.nlargest(SEMANTIC_CANDIDATES,
                                      ((similarity(target, dequantize(blob)), key) for key, blob in rows))
                semantic = [key for score, key in best if score >= max(SEMANTIC_FLOOR, best[0][0] - SEMANTIC_MARGIN)]
            items = []
            pattern = re.compile("|".join(words), re.I)
            for key in fuse(keyword, semantic)[:top_k]:
                path, first, last, body = self.db.execute("""SELECT path,first,last,body FROM chunks
                    JOIN ft ON ft.rowid=id WHERE id=?""", (key,)).fetchone()
                hit = pattern.search(body)
                offset = max(0, min(hit.start() - 90, len(body) - 320)) if hit else 0
                items.append(dict(path=path, start_line=first, end_line=last, snippet=body[offset:offset + 320]))
            return {"items": items}
