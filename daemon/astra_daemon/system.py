from __future__ import annotations

import asyncio
import json
import re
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


def _frequency(path: Path) -> int | None:
    try:
        value = int(path.read_bytes())
        return value if value > 0 else None
    except (OSError, ValueError):
        return None


def read_cpu(root: Path = Path("/sys/devices/system/cpu")) -> dict[str, Any]:
    """Group cores by hardware maximum and give each cluster equal weight."""
    groups = {}
    try:
        cores = sorted(root.glob("cpu[0-9]*"), key=lambda p: (len(p.name), p.name))
    except OSError:
        cores = []
    for core in cores:
        if not core.name[3:].isdigit():
            continue
        freq = core / "cpufreq"
        maximum = _frequency(freq / "cpuinfo_max_freq")
        cap = _frequency(freq / "scaling_max_freq")
        if maximum is None or cap is None:
            continue
        groups.setdefault(maximum, []).append(
            (int(core.name[3:]), cap, _frequency(freq / "scaling_cur_freq"))
        )

    clusters = []
    ratios = []
    for maximum, readings in groups.items():
        cpus, caps, currents = zip(*readings)
        cap = max(caps)
        ratios.append(cap / maximum)
        clusters.append({
            "cpus": list(cpus),
            "cpuinfo_max_khz": maximum,
            "scaling_max_khz": cap,
            "scaling_cur_khz": max(filter(None, currents), default=None),
            "cap_ratio": round(cap / maximum, 4),
        })
    ratio = sum(ratios) / len(ratios) if ratios else None
    return {
        "clusters": clusters,
        "cap_ratio": round(ratio, 4) if ratio is not None else None,
        "throttled": ratio is not None and ratio < 0.6,
    }


THERMAL_ROOT = Path("/sys/class/thermal")

# Linux thermal sysfs reports millidegrees Celsius.
_MILLI = 1000.0
# Plausible range for a real temperature reading. Disconnected NTC sensors on
# Qualcomm devices report -40960 (-40.96 C); BCL/ibat/vbat/socd "zones" are
# current/voltage level monitors, not temperatures, and read near zero.
MIN_VALID_C = 0.0
MAX_VALID_C = 150.0

# CPU sensors on Qualcomm SM8750 (and similar): cpu-<cluster>-<core>-<sensor>,
# cpuss-<cluster>-<n> (CPU subsystem), plus generic names such as cpu0 / cpu-0.
_CPU_CLUSTER = re.compile(r"^cpu(?:ss)?-(\d+)", re.IGNORECASE)
_NON_TEMPERATURE = re.compile(r"(?:^|-)(?:bcl|ibat)(?:-|$)|^vbat$|^socd$", re.IGNORECASE)


def is_cpu_zone(zone_type: str) -> bool:
    # Any "cpu..." zone except cpufreq cooling/policy nodes, matching the
    # previous startswith("cpu") behaviour for names like cpu-thermal.
    name = zone_type.strip().lower()
    return name.startswith("cpu") and not name.startswith("cpufreq")


def cpu_cluster(zone_type: str) -> str:
    match = _CPU_CLUSTER.match(zone_type.strip())
    return match.group(1) if match else "unknown"


def is_valid_temp_c(temp_c: float | None) -> bool:
    return temp_c is not None and MIN_VALID_C < temp_c <= MAX_VALID_C


def _zone_sort_key(zone: dict[str, Any]) -> tuple[int, str]:
    name = str(zone.get("zone", ""))
    suffix = name.removeprefix("thermal_zone")
    return (int(suffix) if suffix.isdigit() else 1 << 30, name)


def _stats(entries: list[dict[str, Any]]) -> dict[str, Any]:
    temps = [e["temp_c"] for e in entries]
    hottest = max(entries, key=lambda e: e["temp_c"])
    return {
        "max_c": round(hottest["temp_c"], 1),
        "avg_c": round(sum(temps) / len(temps), 1),
        "max_zone": hottest["type"],
        "count": len(entries),
    }


def summarize_zones(zones: list[dict[str, Any]]) -> dict[str, Any]:
    """Classify raw thermal zones into CPU clusters and battery/skin/GPU readings."""
    valid: list[dict[str, Any]] = []
    ignored: list[dict[str, Any]] = []
    for z in sorted(zones, key=_zone_sort_key):
        typ = str(z.get("type", ""))
        if _NON_TEMPERATURE.search(typ):
            ignored.append({**z, "reason": "not a temperature sensor"})
        elif not is_valid_temp_c(z.get("temp_c")):
            ignored.append({**z, "reason": "invalid reading"})
        else:
            valid.append(z)

    cpu = [z for z in valid if is_cpu_zone(z["type"])]
    clusters: dict[str, list[dict[str, Any]]] = {}
    for z in cpu:
        clusters.setdefault(cpu_cluster(z["type"]), []).append(z)

    def pick(*predicates) -> float | None:
        for predicate in predicates:
            values = [z["temp_c"] for z in valid if predicate(z["type"].lower())]
            if values:
                return round(max(values), 1)
        return None

    result: dict[str, Any] = {
        "zones": zones,
        "max_c": round(max(z["temp_c"] for z in valid), 1) if valid else None,
        "cpu_c": round(max(z["temp_c"] for z in cpu), 1) if cpu else None,
        "cpu_avg_c": round(sum(z["temp_c"] for z in cpu) / len(cpu), 1) if cpu else None,
        "cpu_max_zone": max(cpu, key=lambda z: z["temp_c"])["type"] if cpu else None,
        "cpu_zones": [{"zone": z.get("zone"), "type": z["type"], "temp_c": z["temp_c"]} for z in cpu],
        "cpu_clusters": {
            key: {
                **_stats(entries),
                "zones": {e["type"]: e["temp_c"] for e in entries},
            }
            for key, entries in sorted(clusters.items())
        },
        "gpu_c": pick(lambda t: t.startswith("gpu")),
        "skin_c": pick(lambda t: t.startswith("skin"), lambda t: t == "xo-therm"),
        "battery_c": pick(lambda t: t == "battery" or t.startswith("battery")),
        "ignored_zones": ignored,
    }
    return result


def read_thermal(root: Path | None = None) -> dict[str, Any]:
    zones: list[dict[str, Any]] = []
    base = root or THERMAL_ROOT
    try:
        entries = sorted(base.glob("thermal_zone*"))
    except OSError:
        entries = []
    for z in entries:
        try:
            raw = int((z / "temp").read_text(encoding="utf-8").strip())
        except (OSError, ValueError):
            continue
        type_file = z / "type"
        try:
            typ = type_file.read_text(encoding="utf-8").strip() or z.name
        except FileNotFoundError:
            typ = z.name
        except (OSError, ValueError):
            continue  # Unknown type: do not guess whether this is a temperature.
        zones.append({"zone": z.name, "type": typ, "temp_c": round(raw / _MILLI, 3)})
    return summarize_zones(zones)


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
    """Battery level/temperature, preferring power-supply sysfs.

    termux-battery-status depends on the Termux:API app and can hang for
    seconds on this device, so it is only a fallback when sysfs is unreadable.
    """
    global _cache
    if time.monotonic() < _cache[0]:
        return _cache[1]
    sysfs = await asyncio.to_thread(_battery_files)
    result = None
    if all(key in sysfs for key in ("percentage", "temperature", "status")):
        result = sysfs
    elif shutil.which("termux-battery-status"):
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
    if not isinstance(result, dict) or not result:
        result = sysfs
    elif result is not sysfs and len(sysfs) > 1:
        # Keep whatever sysfs could read; it is the more reliable source.
        result = {**result, **sysfs}
    _cache = time.monotonic() + 5, result
    return result
