# Astra Daemon

Local HTTP/SSE control plane and background agent worker for Astra Agent Stack.

## Run (Termux)

```bash
export ASTRA_HOME=~/.astra-agent-stack
export PYTHONPATH=/path/to/astra-agent-stack/daemon
python -m astra_daemon
```

## Test

```bash
pip install -e '.[dev]'
python -m pytest -q
```

## Personal memory

The daemon stores personal memory in `$ASTRA_HOME/data/memory.db`. Set
`memory_db_path` in the daemon configuration or override it with
`ASTRA_MEMORY_DB_PATH`. Search uses SQLite FTS5 when available and falls back
to LIKE. The five most relevant matches are available to each chat turn.

Use **Settings → Personal memory → Manage** to search, add or delete entries.
The API accepts `POST /api/memory` with `content` (1–500 characters), optional
`category` (fact, note, preference or project) and optional `tags` (comma-separated
text or a string array). Saving the same content updates its metadata.
`GET /api/memory?q=coffee&limit=50` returns matches and a total count. Omit
`q` for recent entries. Delete an entry with `DELETE /api/memory/{id}`.

Choose **Incognito** before starting a chat, or send `"incognito": true` to
`POST /api/tasks`. This disables recall and all personal memory tools for the
entire task, including follow-ups. Chat messages and tool events still appear
in task history. Deleting a memory leaves earlier chat history intact.

Turn on **Semantic search** in the same section to find memories by meaning,
including across languages. The daemon downloads the 132 MB 8-bit (Q8_0)
`multilingual-e5-small` GGUF once, verifies its SHA-256, and keeps it in
`$ASTRA_HOME/embeddings`. A second llama-server instance with the process name
`astra-embedder` starts on demand on a loopback port and exits after 60 seconds
idle. Each memory's vector is stored as INT8 in `memory.db`, and keyword and
semantic rankings are fused. If the embedder is unavailable, search falls back
to keywords alone. Incognito tasks never invoke it. Use `GET /api/semantic-memory`
for status, `POST /api/semantic-memory` with `{"enabled": true|false}` to toggle,
and `DELETE /api/semantic-memory` to remove the model and stored vectors.

## Android action proposals

The `device_action` tool takes an `action` and a `params` object. For example,
`{"action":"set_alarm","params":{"hour":7,"minute":30}}` proposes an alarm.
Android validates proposals received from the stream or task history. Review
the card and tap **Run** to open the alarm, calendar, web or share interface,
or to copy text to the clipboard. **Dismiss** hides the card for this app session.

## Qwen4 SSD / MoE offload

Qwen4-35B-A3B offload requires llama.cpp b13758 or newer. The Termux
installer defaults to `LLAMA_TAG=master`. Use **Workspace & Models** to
rebuild an older server and download a quantization. Both shards must finish
before the model appears in the **Status** picker. A retry resumes usable
partial files and verifies each shard against its catalog SHA-256.
Keep 2 GiB free in addition to the remaining download size, or set
`ASTRA_DOWNLOAD_MIN_FREE_BYTES` to change this reserve. The daemon counts
remaining bytes for running downloads. Downloads without a known size run separately.

In **Settings**, Auto enables offload for filenames containing
`Qwen4-35B-A3B` regardless of case. On enables it for any model. Off skips
the offload flags. Cache fitting and lazy loading default to enabled.
A positive host cache size requires cache fitting. Leave the host cache blank
for automatic sizing. Start or restart the server
to apply changes.

`GET /api/settings` returns the inference defaults. Send a partial JSON
object to `POST /api/settings` to persist changes, or include those fields
in `POST /api/server/start` or `POST /api/server/restart` for one launch.
The optional `ple_path` sets the server's `--ple` argument. Choose a readable regular
file under the models directory or Astra home. Relative paths start in the
models directory. Symlinks, commas, control characters and parent directory
components are rejected. Use JSON
`null` to clear the path or reset `moe_cache_host_mib` to Auto.
