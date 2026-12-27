from __future__ import annotations

import json
import subprocess
import urllib.request
from pathlib import Path
from typing import Any, Callable, Awaitable

from .system import battery_status, read_meminfo, read_thermal

SAFE_ROOT = Path.home() / ".astra-agent-stack"

ToolHandler = Callable[[dict[str, Any]], Awaitable[dict[str, Any]]]


def tool_specs() -> list[dict[str, Any]]:
    return [
        {
            "type": "function",
            "function": {
                "name": "shell_exec",
                "description": "Run a short shell command under Astra home (non-interactive).",
                "parameters": {
                    "type": "object",
                    "properties": {"command": {"type": "string"}},
                    "required": ["command"],
                },
            },
        },
        {
            "type": "function",
            "function": {
                "name": "read_file",
                "description": "Read a text file under ~/.astra-agent-stack",
                "parameters": {
                    "type": "object",
                    "properties": {"path": {"type": "string"}},
                    "required": ["path"],
                },
            },
        },
        {
            "type": "function",
            "function": {
                "name": "write_file",
                "description": "Write text to a file under ~/.astra-agent-stack",
                "parameters": {
                    "type": "object",
                    "properties": {"path": {"type": "string"}, "content": {"type": "string"}},
                    "required": ["path", "content"],
                },
            },
        },
        {
            "type": "function",
            "function": {
                "name": "list_dir",
                "description": "List directory entries under ~/.astra-agent-stack",
                "parameters": {
                    "type": "object",
                    "properties": {"path": {"type": "string"}},
                    "required": ["path"],
                },
            },
        },
        {
            "type": "function",
            "function": {
                "name": "http_get",
                "description": "HTTP GET a URL (text, max 32 KiB)",
                "parameters": {
                    "type": "object",
                    "properties": {"url": {"type": "string"}},
                    "required": ["url"],
                },
            },
        },
        {
            "type": "function",
            "function": {
                "name": "device_status",
                "description": "Return RAM, thermal, and battery telemetry",
                "parameters": {"type": "object", "properties": {}},
            },
        },
    ]


def _resolve_safe(path: str) -> Path:
    p = (SAFE_ROOT / path).resolve() if not path.startswith("/") else Path(path).resolve()
    if SAFE_ROOT not in p.parents and p != SAFE_ROOT:
        raise PermissionError("Path outside Astra home")
    return p


async def run_tool(name: str, arguments: dict[str, Any]) -> dict[str, Any]:
    handlers: dict[str, ToolHandler] = {
        "shell_exec": _shell_exec,
        "read_file": _read_file,
        "write_file": _write_file,
        "list_dir": _list_dir,
        "http_get": _http_get,
        "device_status": _device_status,
    }
    fn = handlers.get(name)
    if not fn:
        return {"error": f"Unknown tool: {name}"}
    try:
        return await fn(arguments)
    except Exception as exc:  # noqa: BLE001 — tool boundary
        return {"error": str(exc)}


async def _shell_exec(args: dict[str, Any]) -> dict[str, Any]:
    cmd = str(args.get("command", "")).strip()
    if not cmd or len(cmd) > 500:
        return {"error": "Invalid command"}
    proc = subprocess.run(
        cmd,
        shell=True,
        cwd=str(SAFE_ROOT),
        capture_output=True,
        text=True,
        timeout=30,
    )
    return {"stdout": proc.stdout[-8000:], "stderr": proc.stderr[-4000:], "returncode": proc.returncode}


async def _read_file(args: dict[str, Any]) -> dict[str, Any]:
    p = _resolve_safe(str(args["path"]))
    if not p.is_file():
        return {"error": "Not found"}
    text = p.read_text(encoding="utf-8", errors="replace")
    return {"path": str(p), "content": text[:32000]}


async def _write_file(args: dict[str, Any]) -> dict[str, Any]:
    p = _resolve_safe(str(args["path"]))
    p.parent.mkdir(parents=True, exist_ok=True)
    content = str(args.get("content", ""))
    if len(content) > 200_000:
        return {"error": "Content too large"}
    p.write_text(content, encoding="utf-8")
    return {"path": str(p), "bytes": len(content.encode("utf-8"))}


async def _list_dir(args: dict[str, Any]) -> dict[str, Any]:
    p = _resolve_safe(str(args.get("path", ".")))
    if not p.is_dir():
        return {"error": "Not a directory"}
    entries = sorted(x.name for x in p.iterdir())[:200]
    return {"path": str(p), "entries": entries}


async def _http_get(args: dict[str, Any]) -> dict[str, Any]:
    import asyncio

    url = str(args["url"])
    if not url.startswith(("http://", "https://")):
        return {"error": "Only http(s) supported"}

    def _fetch() -> str:
        with urllib.request.urlopen(url, timeout=15) as resp:  # noqa: S310
            data = resp.read(32768)
            return data.decode("utf-8", errors="replace")

    body = await asyncio.to_thread(_fetch)
    return {"url": url, "body": body}


async def _device_status(_args: dict[str, Any]) -> dict[str, Any]:
    return {
        "meminfo_kb": read_meminfo(),
        "thermal": read_thermal(),
        "battery": battery_status(),
    }


def parse_tool_calls(message: dict[str, Any]) -> list[dict[str, Any]]:
    calls: list[dict[str, Any]] = []
    if message.get("tool_calls"):
        calls.extend(message["tool_calls"])
    return calls


def tool_call_name(call: dict[str, Any]) -> str:
    fn = call.get("function") or {}
    return str(fn.get("name", ""))


def tool_call_args(call: dict[str, Any]) -> dict[str, Any]:
    fn = call.get("function") or {}
    raw = fn.get("arguments", "{}")
    if isinstance(raw, dict):
        return raw
    try:
        return json.loads(raw)
    except json.JSONDecodeError:
        return {}