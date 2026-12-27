from __future__ import annotations

import json
import shutil
import subprocess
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


def read_thermal() -> list[dict[str, Any]]:
    zones: list[dict[str, Any]] = []
    base = Path("/sys/class/thermal")
    if not base.is_dir():
        return zones
    for z in sorted(base.glob("thermal_zone*")):
        try:
            temp = int((z / "temp").read_text(encoding="utf-8").strip())
            typ = (z / "type").read_text(encoding="utf-8").strip() if (z / "type").is_file() else z.name
            zones.append({"zone": z.name, "type": typ, "temp_c": temp / 1000.0})
        except (OSError, ValueError):
            continue
    return zones


def battery_status() -> dict[str, Any]:
    if shutil.which("termux-battery-status"):
        try:
            raw = subprocess.check_output(["termux-battery-status"], text=True, timeout=5)
            return json.loads(raw)
        except (subprocess.SubprocessError, json.JSONDecodeError, FileNotFoundError):
            pass
    out: dict[str, Any] = {"source": "sysfs"}
    ps = Path("/sys/class/power_supply/battery")
    for key, fname in (("status", "status"), ("capacity", "capacity")):
        p = ps / fname
        if p.is_file():
            out[key] = p.read_text(encoding="utf-8").strip()
    return out