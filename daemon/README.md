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

## Android action proposals

The `device_action` tool takes an `action` and a `params` object. For example,
`{"action":"set_alarm","params":{"hour":7,"minute":30}}` proposes an alarm.
Android validates proposals received from the stream or task history. Review
the card and tap **Run** to open the alarm, calendar, web or share interface,
or to copy text to the clipboard. **Dismiss** hides the card for this app session.
