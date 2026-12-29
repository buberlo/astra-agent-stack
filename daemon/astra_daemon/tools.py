import asyncio
import ipaddress
import os
import re
import shlex
import shutil
import signal
import socket
import tempfile
import time
from pathlib import Path

import aiohttp
from yarl import URL

from .android_sdk import build_android_apk
from .config import DaemonConfig
from .device_action import FIELDS, propose
from .memory import CATEGORIES, MemoryStore
from .shell_commands import COMMANDS, command_args
from .system import battery_status, read_cpu, read_meminfo, read_thermal, summarize_zones

SPECS = {
    "memory_save": ("Remember personal information (1-500 characters). Optional comma-separated tags.", "content", "category tags"),
    "memory_search": ("Search personal memories, default limit 5", "query", "limit"),
    "memory_forget": ("Delete a saved memory by ID", "memory_id", ""),
    "device_action": (
        "Propose an action. Tell the user to tap Run on the card. Never claim execution. "
        "params by action: copy_clipboard(text), set_alarm(hour,minute,message?), "
        "create_calendar_event(title,start_iso,end_iso?,description?) using ISO-8601 datetimes, "
        "open_url(url) HTTP(S) only, share_text(text,subject?).", "action params", "",
    ),
    "build_android_apk": ("Compile and debug-sign an Android Java project in the workspace", "project_dir", "output_name"),
    "shell_exec": (
        "Run one workspace command: " + ", ".join(sorted(COMMANDS))
        + ". Relative paths only. Put flags first. cp/mv accept one regular file and a destination. "
        "No expansions or pipelines.",
        "command",
        "cwd timeout_s",
    ),
    "read_file": ("Read workspace text lines", "path", "start_line max_lines"),
    "write_file": ("Atomically write workspace text", "path content", "create_dirs"),
    "edit_file": ("Replace an exact string in a workspace file", "path old_text new_text", "replace_all"),
    "list_dir": ("List workspace entries", "", "path recursive max_entries"),
    "workspace_search": ("Search indexed workspace passages by meaning or keywords. Optional path glob.", "query", "top_k glob"),
    "search_files": ("Find matching lines in workspace files", "query", "path glob regex max_matches"),
    "http_get": ("Fetch public HTTP(S) text", "url", "max_bytes"),
    "device_status": ("Read CPU caps, memory, thermal, battery and inference status", "", "verbose"),
}


PROFILES = ("all", "coding", "chat_only", "memory", "custom")
CODING_TOOLS = {
    "read_file", "write_file", "edit_file", "list_dir", "search_files", "workspace_search", "shell_exec",
    "command", "build_android_apk", "device_status", "http_get",
}
MEMORY_TOOLS = {"memory_save", "memory_search", "memory_forget", "device_status"}


def resolve_tools(profile, custom=None, memory_enabled=True):
    names = {
        "all": SPECS, "coding": CODING_TOOLS, "chat_only": (),
        "memory": MEMORY_TOOLS, "custom": custom or (),
    }[profile]
    return frozenset(name for name in SPECS if name in names and
                     (memory_enabled or (name != "workspace_search" and not name.startswith("memory_"))))


def tool_specs(allowed=None):
    types = {
        k: "integer"
        for k in ["start_line", "max_lines", "max_entries", "max_matches", "max_bytes", "timeout_s"]
    }
    types.update({k: "boolean" for k in ["create_dirs", "recursive", "replace_all", "regex", "verbose"]})
    schemas = {
        "limit": {"type": "integer"},
        "top_k": {"type": "integer", "minimum": 1, "maximum": 5, "default": 3},
        "category": {"type": "string", "enum": list(CATEGORIES)},
        "action": {"type": "string", "enum": list(FIELDS)},
        "params": {"type": "object", "properties": {
            key: {"type": "integer" if key in ("hour", "minute") else "string"}
            for key in sorted(set.union(*FIELDS.values()))
        }},
    }
    return [
        {
            "type": "function",
            "function": {
                "name": name,
                "description": desc,
                "parameters": {
                    "type": "object",
                    "properties": {
                        k: schemas.get(k, {"type": types.get(k, "string")}) for k in (required + " " + optional).split()
                    },
                    "required": required.split(),
                },
            },
        }
        for name, (desc, required, optional) in SPECS.items()
        if allowed is None or name in allowed
    ]


def limit(value, cap):
    return min(cap, max(1, int(value)))


class Workspace:
    def __init__(self, cfg):
        self.last_written = None
        self.root = cfg.workspace_dir.resolve()
        home = cfg.astra_home.resolve()
        if self.root.is_relative_to(home) or home.is_relative_to(self.root):
            raise PermissionError("Workspace and daemon home must be separate")
        self.root.mkdir(parents=True, exist_ok=True)

    def resolve(self, path):
        if "\0" in path or Path(path).is_absolute() or ".." in Path(path).parts:
            raise PermissionError("Expected a relative workspace path")
        p = self.root
        for part in Path(path).parts:
            p = p / part
            if p.is_symlink():
                raise PermissionError("Symlinks are not permitted")
        if not p.resolve().is_relative_to(self.root):
            raise PermissionError("Outside workspace")
        return p

    def rel(self, p):
        return str(p.relative_to(self.root))

    def preview(self, path, max_bytes):
        p = self.resolve(path)
        st = p.stat()
        if not p.is_file():
            raise ValueError("Expected regular file")
        with p.open("rb") as f:
            data = f.read(limit(max_bytes, 262144))
        binary = b"\0" in data[:4096]
        return {
            "path": self.rel(p),
            "mtime": st.st_mtime,
            "size_bytes": st.st_size,
            "is_binary": binary,
            "content": "" if binary else data.decode(errors="replace"),
            "truncated": len(data) < st.st_size,
        }

    def read_file(self, path, start_line=1, max_lines=300):
        p = self.resolve(path)
        if not p.is_file():
            raise FileNotFoundError(path)
        start = max(1, int(start_line))
        stop = start + limit(max_lines, 1000)
        data = bytearray()
        total = 0
        end = start - 1
        cut = False
        with p.open("rb") as f:
            if b"\0" in f.peek(4096)[:4096]:
                raise ValueError("Binary file")
            for total, line in enumerate(f, 1):
                if start <= total < stop and len(data) < 65536:
                    room = 65536 - len(data)
                    data.extend(line[:room])
                    cut |= len(line) > room
                    end = total
        return {
            "path": self.rel(p),
            "start_line": start,
            "end_line": end,
            "total_lines": total,
            "size_bytes": p.stat().st_size,
            "truncated": cut or end < total,
            "content": data.decode(errors="replace"),
        }

    def write_file(self, path, content, create_dirs=True):
        p = self.resolve(path)
        data = content.encode()
        if len(data) > 524288 or p == self.root:
            raise ValueError("Invalid target or content exceeds 512 KiB")
        if create_dirs:
            p.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.NamedTemporaryFile(dir=p.parent, delete=False) as tmp:
            try:
                tmp.write(data)
                tmp.flush()
                mtime = os.fstat(tmp.fileno()).st_mtime
                tmp.close()
                os.replace(tmp.name, p)
                self.last_written = content
            finally:
                Path(tmp.name).unlink(missing_ok=True)
        return {"path": self.rel(p), "mtime": mtime, "bytes": len(data), "lines": len(content.splitlines())}

    def edit_file(self, path, old_text, new_text, replace_all=False):
        p = self.resolve(path)
        if not p.is_file() or p.stat().st_size > 524288 or not old_text:
            raise ValueError("Expected small text file and non-empty old_text")
        data = p.read_bytes()
        text = data.decode()
        n = text.count(old_text)
        if not n or (n > 1 and not replace_all):
            raise ValueError(f"Expected unique match, found {n}")
        result = self.write_file(path, text.replace(old_text, new_text))
        return {"path": self.rel(p), "mtime": result["mtime"], "replacements": n, "old_bytes": len(data), "new_bytes": result["bytes"]}

    def walk(self, p, recursive):
        if not p.is_dir():
            raise NotADirectoryError(str(p))
        children = [c for c in p.iterdir() if not c.is_symlink() and not (recursive and c.name == ".git")]
        for child in sorted(children, key=lambda x: (not x.is_dir(), x.name)):
            yield child
            if recursive and child.is_dir():
                yield from self.walk(child, True)

    def list_dir(self, path=".", recursive=False, max_entries=200):
        p = self.resolve(path)
        entries = []
        cap = limit(max_entries, 2000)
        for c in self.walk(p, recursive):
            if len(entries) == cap:
                return {"path": self.rel(p), "entries": entries, "truncated": True}
            st = c.stat()
            entries.append(
                {
                    "name": c.name,
                    "rel_path": self.rel(c),
                    "type": "dir" if c.is_dir() else "file",
                    "size_bytes": st.st_size,
                    "mtime": st.st_mtime,
                }
            )
        return {"path": self.rel(p), "entries": entries, "truncated": False}

    def search_files(self, query, path=".", glob=None, regex=False, max_matches=100):
        pattern = re.compile(query if regex else re.escape(query))
        matches = []
        cap = limit(max_matches, 500)
        for p in self.walk(self.resolve(path), True):
            if (
                not p.is_file()
                or p.stat().st_size > 2097152
                or (glob and not p.relative_to(self.root).match(glob))
            ):
                continue
            data = p.read_bytes()
            if b"\0" in data[:4096]:
                continue
            for i, line in enumerate(data.decode(errors="replace").splitlines(), 1):
                if pattern.search(line):
                    if len(matches) == cap:
                        return {"query": query, "matches": matches, "truncated": True}
                    matches.append({"path": self.rel(p), "line": i, "text": line[:2048]})
        return {"query": query, "matches": matches, "truncated": False}

    def command(self, args):
        cwd = self.resolve(args.get("cwd", "."))
        cmd = args["command"]
        words = shlex.split(cmd)
        if not words or len(cmd) > 4096 or words[0] not in COMMANDS or re.search(r"[;&|<>$`\n]", cmd):
            raise PermissionError("Unsupported shell command")
        name = words[0]
        binary = shutil.which(name)
        if not binary or not os.path.isabs(binary):
            raise ValueError("Missing executable")

        def resolve_operand(word):
            if not word:
                raise PermissionError("Empty path")
            return self.resolve(str(cwd.relative_to(self.root) / word))

        argv = [binary, *command_args(name, words[1:], resolve_operand)]
        tmp = self.resolve(".tmp")
        tmp.mkdir(exist_ok=True)
        return (
            cwd,
            argv,
            # Keep tools such as file from loading workspace-controlled dotfiles.
            {"HOME": "/dev/null", "TMPDIR": str(tmp), "PATH": str(Path(binary).parent)},
        )


async def shell_exec(workspace, args):
    cwd, argv, env = await asyncio.to_thread(workspace.command, args)
    timeout = max(0.01, min(120, float(args.get("timeout_s", 30))))
    start = time.monotonic()
    proc = await asyncio.create_subprocess_exec(
        *argv,
        cwd=cwd,
        env=env,
        stdin=asyncio.subprocess.DEVNULL,
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
        start_new_session=True,
    )

    async def drain(stream, cap):
        out = bytearray()
        while chunk := await stream.read(16384):
            out.extend(chunk[: cap + 1 - len(out)])
        return out[:cap].decode(errors="replace"), len(out) > cap

    readers = asyncio.gather(drain(proc.stdout, 16384), drain(proc.stderr, 8192), proc.wait())
    timed_out = False
    try:
        await asyncio.wait_for(asyncio.shield(readers), timeout)
    except (TimeoutError, asyncio.CancelledError) as exc:
        try:
            os.killpg(proc.pid, signal.SIGKILL)
        except ProcessLookupError:
            pass
        await readers
        if isinstance(exc, asyncio.CancelledError):
            raise
        timed_out = True
    (out, a), (err, b), rc = readers.result()
    return {
        "stdout": out,
        "stderr": err,
        "returncode": rc,
        "truncated": a or b,
        "timed_out": timed_out,
        "duration_ms": int((time.monotonic() - start) * 1000),
    }


async def http_get(args, allow_private=False):
    url = URL(args["url"])
    cap = limit(args.get("max_bytes", 32768), 131072)
    # Isolate untrusted origins from the inference client's pool and cookies.
    async with (
        asyncio.timeout(15),
        aiohttp.ClientSession(
            connector=aiohttp.TCPConnector(force_close=True),
            cookie_jar=aiohttp.DummyCookieJar(),
            auto_decompress=False,
        ) as client,
    ):
        for _ in range(6):
            if url.scheme not in ("http", "https") or not url.raw_host or url.user is not None:
                raise ValueError("Expected HTTP(S) URL without credentials")
            rows = await asyncio.get_running_loop().getaddrinfo(
                url.raw_host, url.port, type=socket.SOCK_STREAM
            )
            ips = [ipaddress.ip_address(row[4][0]) for row in rows]
            if not allow_private and any(
                not ip.is_global or ip.is_multicast or ip.is_loopback or ip.is_link_local for ip in ips
            ):
                raise PermissionError("Private address blocked")
            # Connect to the checked address, preserving Host and TLS verification.
            ip = next((i for i in ips if i.version == 4), ips[0])
            async with client.get(
                url.with_host(str(ip)),
                headers={"Host": url.raw_authority, "Accept-Encoding": "identity"},
                server_hostname=url.raw_host,
                allow_redirects=False,
            ) as resp:
                if resp.status in {301, 302, 303, 307, 308} and "Location" in resp.headers:
                    url = url.join(URL(resp.headers["Location"]))
                    continue
                try:
                    data = await resp.content.readexactly(cap + 1)
                except asyncio.IncompleteReadError as exc:
                    data = exc.partial
                return {
                    "url": str(url),
                    "status": resp.status,
                    "content_type": resp.content_type,
                    "body": data[:cap].decode(errors="replace"),
                    "truncated": len(data) > cap,
                }
        raise ValueError("Too many redirects")


async def device_status(cfg, llama, verbose: bool = False):
    if not isinstance(verbose, bool):
        raise ValueError("verbose must be a boolean")
    mem, thermal, battery, frequencies = await asyncio.gather(
        asyncio.to_thread(read_meminfo), asyncio.to_thread(read_thermal), battery_status(),
        asyncio.to_thread(read_cpu),
    )
    server = await llama.status() if llama else {}
    if not verbose:
        summary = summarize_zones(thermal["zones"])
        cpu = [z["temp_c"] for z in summary["cpu_zones"]]
        total = mem.get("MemTotal")
        available = mem.get("MemAvailable", mem.get("MemFree"))
        try:
            load = [round(value, 2) for value in os.getloadavg()]
        except (AttributeError, OSError):
            load = None
        return {
            "cpu": {key: frequencies[key] for key in ("cap_ratio", "throttled")},
            "cpu_max_c": round(max(cpu), 1) if cpu else None,
            "cpu_avg_c": round(sum(cpu) / len(cpu), 1) if cpu else None,
            "cpu_max_zone": summary["cpu_max_zone"],
            "cpu_clusters": {
                key: {k: v for k, v in cluster.items() if k != "zones"}
                for key, cluster in summary["cpu_clusters"].items()
            },
            "skin_c": summary["skin_c"],
            "max_c": summary["max_c"],
            "battery": {
                "percent": battery.get("percentage") if battery.get("percentage") is not None else battery.get("capacity"),
                "temp_c": battery.get("temperature") if battery.get("temperature") is not None else thermal.get("battery_c"),
                "status": battery.get("status"),
            },
            "ram_used_mb": round((total - available) / 1024) if None not in (total, available) else None,
            "ram_total_mb": round(total / 1024) if total is not None else None,
            "load_avg": load,
            "llama_status": server.get("status"),
        }
    return {
        "cpu": frequencies,
        "meminfo": mem,
        "meminfo_kb": mem,
        "thermal": thermal,
        "battery": battery,
        "llama_server": server,
        "wake_lock": {"active": (cfg.astra_home / "state/wakelock.active").is_file()},
    }


async def run_tool(name, arguments, cfg=None, llama=None, *, memory=None, workspace_index=None, incognito=False,
                   emit=None, artifact_history=None, task_id=None):
    try:
        cfg = cfg or DaemonConfig.load()
        if name not in SPECS:
            raise ValueError(f"Unknown tool: {name}")
        if name == "workspace_search":
            if incognito or workspace_index is None:
                raise ValueError("Workspace search is disabled")
            params = {k: v for k, v in arguments.items() if v is not None or k not in ("top_k", "glob")}
            return await asyncio.to_thread(workspace_index.search, **params)
        if name.startswith("memory_"):
            if incognito:
                raise ValueError("Personal memory is disabled in incognito mode")
            memory = memory or await asyncio.to_thread(MemoryStore, cfg.memory_db_path)
            return await asyncio.to_thread(getattr(memory, name.removeprefix("memory_")), **arguments)
        if name == "device_action":
            proposal = propose(**arguments)
            if emit is None:
                raise ValueError("A task is required to propose a device action")
            emit("device_action", params=arguments["params"], **proposal)
            return dict(proposal, status="proposed", requires_user_tap=True)
        if name == "http_get":
            return await http_get(arguments, cfg.allow_private_http)
        if name == "device_status":
            return await device_status(cfg, llama, verbose=arguments.get("verbose", False))
        workspace = await asyncio.to_thread(Workspace, cfg)
        if name == "build_android_apk":
            return await asyncio.to_thread(build_android_apk, workspace, **arguments)
        if name == "shell_exec":
            return await shell_exec(workspace, arguments)
        result = await asyncio.to_thread(getattr(workspace, name), **arguments)
        if artifact_history is not None and task_id and workspace.last_written is not None:
            artifact_history.record(task_id, result["path"], workspace.last_written)
        return result
    except Exception as exc:  # noqa: BLE001 - return tool failures to the model for recovery
        return {"error": str(exc) or type(exc).__name__}
