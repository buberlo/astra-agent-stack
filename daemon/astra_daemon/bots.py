"""Persisted bot settings, shared by the API and the task worker."""

import json
import time
import uuid

from .tools import PROFILES, SPECS

ICONS = ("spark", "android", "translate", "pen", "code", "book", "brain", "wrench", "chat", "star")
COLORS = ("#38BDF8", "#34D399", "#A78BFA", "#FBBF24", "#FB7185", "#949EB0")
DEFAULTS = {
    "name": "", "description": "", "avatar": {"kind": "icon", "value": "spark"},
    "accent_color": COLORS[0], "system_prompt": "", "temperature": None,
    "max_tokens": None, "model_id": None, "tool_profile": "all", "allowed_tools": None,
    "memory_mode": "inherit", "starter_prompts": [],
}
BUILTINS = {
    "astra": {
        "name": "Astra", "description": "Chat with Astra on your device.",
        "starter_prompts": ["Explore my workspace", "Build a simple Android app",
                            "Check device health", "Help me plan a project"],
    },
    "android-builder": {
        "name": "Android Builder", "description": "Builds and signs Android APKs on this tablet.",
        "avatar": {"kind": "icon", "value": "android"}, "accent_color": COLORS[1],
        "tool_profile": "coding", "temperature": 0.2,
        "system_prompt": "You are Android Builder. Create and edit native Android apps in the workspace. "
                         "Build and sign the APK, fix compilation errors, and report the resulting file path.",
        "starter_prompts": ["Build an Android app that ...", "Fix the build errors in ...", "Add a feature to ..."],
    },
    "translator": {
        "name": "Translator", "description": "Translates text while preserving formatting.",
        "avatar": {"kind": "icon", "value": "translate"}, "accent_color": COLORS[2],
        "tool_profile": "chat_only", "temperature": 0.2, "memory_mode": "off",
        "system_prompt": "Detect the source language and translate into the requested language. "
                         "Output only the translation. Preserve the original formatting.",
        "starter_prompts": ["Translate to German: ...", "Translate to English: ..."],
    },
    "writer": {
        "name": "Writer", "description": "Drafts, edits and summarizes your writing.",
        "avatar": {"kind": "icon", "value": "pen"}, "accent_color": COLORS[3],
        "tool_profile": "memory", "temperature": 0.7,
        "system_prompt": "You are a writer and editor. Draft clear, concise prose for the intended audience. "
                         "When editing, preserve the author's meaning, facts and voice.",
        "starter_prompts": ["Rewrite this more clearly: ...", "Draft a short email about ...", "Summarize: ..."],
    },
}


class BotError(ValueError):
    def __init__(self, code, message=None, status=400):
        super().__init__(message or code.replace("_", " ").capitalize())
        self.code = code
        self.status = status


def settings(values):
    """Validate a complete API settings object and map it to database columns."""
    data = {**DEFAULTS, **values}
    if data.keys() - DEFAULTS.keys():
        raise BotError("invalid_field", "Unknown or read-only bot field")
    for field, cap in (("name", 40), ("description", 140), ("system_prompt", 8000), ("model_id", 128)):
        value = data[field]
        if field == "model_id" and value is None:
            continue
        if field == "name" and isinstance(value, str):
            data[field] = value = value.strip()
        if not isinstance(value, str) or len(value) > cap or (field == "name" and not value):
            raise BotError("invalid_" + field, f"{field} must have {int(field == 'name')} to {cap} characters")

    avatar = data.pop("avatar")
    if not isinstance(avatar, dict):
        raise BotError("invalid_avatar")
    kind, value = avatar.get("kind"), avatar.get("value")
    if not isinstance(value, str) or not (
        (kind == "icon" and value in ICONS) or (kind == "emoji" and value.strip() and len(value) <= 16)
    ):
        raise BotError("invalid_avatar", "Choose a registered icon or an emoji up to 16 characters")
    data.update(avatar_kind=kind, avatar_value=value)
    color = data["accent_color"]
    if not isinstance(color, str) or color.upper() not in COLORS:
        raise BotError("invalid_accent_color", "Choose an accent from the palette")
    data["accent_color"] = color.upper()
    temp, cap = data["temperature"], data["max_tokens"]
    if temp is not None and (type(temp) not in (int, float) or not 0 <= temp <= 2):
        raise BotError("invalid_temperature", "Temperature must be between 0 and 2")
    if cap is not None and (type(cap) is not int or not 64 <= cap <= 32768):
        raise BotError("invalid_max_tokens", "Max tokens must be an integer from 64 to 32768")
    if data["memory_mode"] not in ("inherit", "on", "off"):
        raise BotError("invalid_memory_mode")
    if data["tool_profile"] not in PROFILES:
        raise BotError("invalid_tool_profile")
    tools = data.pop("allowed_tools")
    custom = data["tool_profile"] == "custom"
    if tools is not None or custom:
        if not isinstance(tools, list) or any(not isinstance(t, str) or t not in SPECS for t in tools):
            raise BotError("invalid_allowed_tools", "Provide a list of registered tool names")
    data["allowed_tools_json"] = json.dumps(tools) if custom else None
    prompts = data.pop("starter_prompts")
    if not isinstance(prompts, list) or len(prompts) > 4 or any(
        not isinstance(p, str) or len(p.strip()) > 200 for p in prompts
    ):
        raise BotError("invalid_starter_prompts", "Provide up to four prompts of at most 200 characters each")
    data["starter_prompts_json"] = json.dumps([p.strip() for p in prompts])
    return data


def builtin(bot_id):
    return dict(settings(BUILTINS[bot_id]), sort_order=list(BUILTINS).index(bot_id), is_builtin=1)


def insert(conn, bot_id, fields, *, seed=False):
    now = time.time()
    row = dict(fields, id=bot_id, created_at=now, updated_at=now)
    verb = "INSERT OR IGNORE" if seed else "INSERT"
    conn.execute(f"{verb} INTO bots ({','.join(row)}) VALUES ({','.join(':'+k for k in row)})", row)


def seed_bots(conn):
    for bot_id in BUILTINS:
        insert(conn, bot_id, builtin(bot_id), seed=True)


def serialize(row):
    bot = dict(row)
    del bot["deleted_at"]
    bot["avatar"] = {"kind": bot.pop("avatar_kind"), "value": bot.pop("avatar_value")}
    bot["is_builtin"] = bool(bot["is_builtin"])
    bot["allowed_tools"] = json.loads(bot.pop("allowed_tools_json") or "null")
    bot["starter_prompts"] = json.loads(bot.pop("starter_prompts_json"))
    return bot


SUMMARY = """SELECT b.*, count(t.id) chat_count,
    count(CASE WHEN t.status IN ('queued','running') THEN 1 END) running_count,
    max(t.updated_at) last_activity_at FROM bots b LEFT JOIN tasks t ON t.bot_id=b.id"""


class BotStore:
    def __init__(self, connect):
        self.connect = connect

    def list(self, archived=False):
        condition = "IS NOT NULL" if archived else "IS NULL"
        with self.connect() as conn:
            return [serialize(r) for r in conn.execute(
                f"{SUMMARY} WHERE b.deleted_at {condition} GROUP BY b.id ORDER BY b.sort_order,b.created_at"
            )]

    def get(self, bot_id, *, for_turn=False):
        with self.connect() as conn:
            # Kept chats retain their original policy even after archival.
            query = "SELECT * FROM bots WHERE id=?" if for_turn else (
                SUMMARY + " WHERE b.id=? AND b.deleted_at IS NULL GROUP BY b.id"
            )
            row = conn.execute(query, (bot_id,)).fetchone()
            if not row:
                raise BotError("unknown_bot", status=404)
            return serialize(row)

    def save(self, body, bot_id=None, *, reset=False):
        with self.connect() as conn:
            conn.execute("BEGIN IMMEDIATE")
            if bot_id is None:
                fields = settings(body)
                fields["sort_order"] = conn.execute("SELECT max(sort_order)+1 FROM bots").fetchone()[0]
            else:
                row = conn.execute("SELECT * FROM bots WHERE id=?", (bot_id,)).fetchone()
                if not row or (not reset and row["deleted_at"] is not None):
                    raise BotError("unknown_bot", status=404)
                if reset:
                    if not row["is_builtin"]:
                        raise BotError("not_builtin")
                    fields = dict(builtin(bot_id), deleted_at=None)
                else:
                    current = serialize(row)
                    fields = settings({**{k: current[k] for k in DEFAULTS}, **body})

            # SQLite lower() only folds ASCII. Check Unicode names under the same write lock.
            active = conn.execute("SELECT id,name FROM bots WHERE deleted_at IS NULL")
            if any(r["id"] != bot_id and r["name"].casefold() == fields["name"].casefold() for r in active):
                raise BotError("duplicate_bot_name", "An active bot already has that name", 409)
            if bot_id is None:
                bot_id = str(uuid.uuid4())
                insert(conn, bot_id, fields)
            else:
                fields["updated_at"] = time.time()
                assignments = ",".join(f"{key}=:{key}" for key in fields)
                conn.execute(f"UPDATE bots SET {assignments} WHERE id=:id", dict(fields, id=bot_id))
        return self.get(bot_id)

    def delete(self, bot_id, chats):
        if bot_id == "astra":
            raise BotError("cannot_delete_default_bot")
        if chats not in ("keep", "move_to_astra"):
            raise BotError("invalid_chats", "Choose keep or move_to_astra")
        with self.connect() as conn:
            now = time.time()
            result = conn.execute("UPDATE bots SET deleted_at=?,updated_at=? WHERE id=? AND deleted_at IS NULL",
                                  (now, now, bot_id))
            if not result.rowcount:
                raise BotError("unknown_bot", status=404)
            if chats == "move_to_astra":
                conn.execute("UPDATE tasks SET bot_id='astra' WHERE bot_id=?", (bot_id,))

    def reorder(self, ids):
        with self.connect() as conn:
            conn.execute("BEGIN IMMEDIATE")
            active = {r[0] for r in conn.execute("SELECT id FROM bots WHERE deleted_at IS NULL")}
            if (not isinstance(ids, list) or not all(isinstance(i, str) for i in ids)
                    or len(ids) != len(active) or set(ids) != active):
                raise BotError("invalid_ids", "List every active bot ID exactly once")
            now = time.time()
            conn.executemany("UPDATE bots SET sort_order=?,updated_at=? WHERE id=?",
                             [(order, now, key) for order, key in enumerate(ids)])
