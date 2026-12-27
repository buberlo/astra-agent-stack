from __future__ import annotations

import asyncio
import json
import shutil
import time
from pathlib import Path
from typing import Any


def read_meminfo() -> dict[str, int]:
    info: dict[str, int] = {}
    try:
        for line in Path("/proc/meminfo").read_text(encoding="utf-8").splitlines():
            parts = line.split()
            if len(parts) >= 2 and parts[1].isdigit():
                info[parts[0].rstrip(":")] = int(parts[1])  # kB
    except OSError:
        pass
    return info


def read_thermal() -> dict[str, Any]:
    zones: list[dict[str, Any]] = []
    base = Path("/sys/class/thermal")
    for z in sorted(base.glob("thermal_zone*")):
        try:
            temp = int((z / "temp").read_text(encoding="utf-8").strip())
            typ = (z / "type").read_text(encoding="utf-8").strip() if (z / "type").is_file() else z.name
            zones.append({"zone": z.name, "type": typ, "temp_c": temp / 1000.0})
        except (OSError, ValueError):
            continue
    result = {"zones": zones, "max_c": max((z["temp_c"] for z in zones), default=None)}
    for key, prefixes in {
        "cpu": ("cpu",),
        "gpu": ("gpu",),
        "skin": ("skin", "xo-therm"),
        "battery": ("battery",),
    }.items():
        result[key + "_c"] = max(
            (z["temp_c"] for z in zones if z["type"].lower().startswith(prefixes)), default=None
        )
    return result


def _battery_files():
    out = {"source": "sysfs"}
    for key in ("status", "capacity", "temp"):
        try:
            value = (Path("/sys/class/power_supply/battery") / key).read_text().strip()
            if key == "capacity":
                out["percentage"] = out["capacity"] = int(value)
            elif key == "temp":
                out["temperature"] = int(value) / 10
            else:
                out[key] = value
        except (OSError, ValueError):
            pass
    return out


_cache = (0.0, {})


async def battery_status():
    global _cache
    if time.monotonic() < _cache[0]:
        return _cache[1]
    result = None
    if shutil.which("termux-battery-status"):
        proc = None
        try:
            proc = await asyncio.create_subprocess_exec(
                "termux-battery-status", stdout=asyncio.subprocess.PIPE
            )
            raw, _ = await asyncio.wait_for(proc.communicate(), 2)
            if not proc.returncode:
                result = json.loads(raw)
        except (TimeoutError, OSError, ValueError):
            pass
        finally:
            if proc and proc.returncode is None:
                try:
                    proc.kill()
                except ProcessLookupError:
                    pass
                await proc.wait()
    if not isinstance(result, dict):
        result = await asyncio.to_thread(_battery_files)
    _cache = time.monotonic() + 5, result
    return result
