import time
from pathlib import Path

import pytest
from astra_daemon import system
from astra_daemon import tools

# Snapshot of the RedMagic Astra (SM8750) thermal zones, idle.
SM8750_IDLE = {
    "pm8550-bcl-lvl0": 0, "aoss-0": 29900, "pm8550-bcl-lvl1": 0, "cpu-0-0-0": 35300,
    "pm8550-bcl-lvl2": 0, "cpu-0-0-1": 32300, "vbat": 58, "cpu-0-1-0": 32300,
    "pmih010x-ibat-lvl0": 193, "cpu-0-1-1": 33400, "pmih010x-ibat-lvl1": 350,
    "cpu-0-2-0": 31500, "cpu-0-2-1": 31100, "cpu-0-3-0": 31100, "cpu-0-3-1": 31100,
    "cpu-0-4-0": 34600, "cpu-0-4-1": 32600, "cpu-0-5-0": 32300, "cpu-0-5-1": 31900,
    "cpuss-0-0": 33000, "cpuss-0-1": 32300, "aoss-1": 30500, "cpu-1-0-0": 31200,
    "cpu-1-0-1": 31200, "cpu-1-1-0": 32000, "cpu-1-1-1": 31600, "cpuss-1-0": 31600,
    "cpuss-1-1": 31200, "gpuss-0": 30300, "gpuss-7": 30700, "ddr": 30800, "socd": 3,
    "skin-msm-therm": 29365, "pa-therm1": -40960, "sidekey-therm": -40960,
    "xo-therm": 30366, "pmih010x_lite_tz": 62711, "usb": 27000, "wireless": None,
    "battery": 28900,
}


def make_sysfs(root: Path, zones: dict[str, int | None]) -> Path:
    for index, (typ, raw) in enumerate(zones.items()):
        zone = root / f"thermal_zone{index}"
        zone.mkdir(parents=True)
        (zone / "type").write_text(typ + "\n")
        if raw is not None:
            (zone / "temp").write_text(f"{raw}\n")
    return root


def test_sm8750_idle_fixture(tmp_path):
    thermal = system.read_thermal(make_sysfs(tmp_path, SM8750_IDLE))
    assert thermal["cpu_c"] == 35.3
    assert thermal["cpu_max_zone"] == "cpu-0-0-0"
    assert len(thermal["cpu_zones"]) == 20
    assert set(thermal["cpu_clusters"]) == {"0", "1"}
    assert thermal["cpu_clusters"]["0"]["count"] == 14
    assert thermal["cpu_clusters"]["1"]["count"] == 6
    assert thermal["cpu_clusters"]["1"]["max_c"] == 32.0
    assert thermal["skin_c"] == 29.4
    assert thermal["battery_c"] == 28.9
    assert thermal["gpu_c"] == 30.7
    ignored = {z["type"] for z in thermal["ignored_zones"]}
    assert {"vbat", "socd", "pm8550-bcl-lvl0", "pmih010x-ibat-lvl1", "pa-therm1"} <= ignored
    assert "wireless" not in {z["type"] for z in thermal["zones"]}
    # Raw zone list stays available for verbose output.
    assert len(thermal["zones"]) == len(SM8750_IDLE) - 1


def test_cpu_load_spike_is_reported_from_cpu_zones(tmp_path):
    zones = dict(SM8750_IDLE)
    zones.update({"cpu-1-1-1": 103100, "cpu-0-4-1": 101900, "cpuss-0-0": 91500})
    thermal = system.read_thermal(make_sysfs(tmp_path, zones))
    assert thermal["cpu_c"] == 103.1
    assert thermal["cpu_max_zone"] == "cpu-1-1-1"
    assert thermal["cpu_clusters"]["1"]["max_zone"] == "cpu-1-1-1"
    assert thermal["max_c"] == 103.1


def test_invalid_cpu_readings_are_filtered(tmp_path):
    zones = {"cpu-0-0-0": 42000, "cpu-0-0-1": 0, "cpu-0-1-0": -40960, "cpu-0-1-1": 200000,
             "cpuss-0-0": 39000}
    thermal = system.read_thermal(make_sysfs(tmp_path, zones))
    assert [z["type"] for z in thermal["cpu_zones"]] == ["cpu-0-0-0", "cpuss-0-0"]
    assert thermal["cpu_c"] == 42.0
    assert thermal["cpu_avg_c"] == 40.5
    assert thermal["max_c"] == 42.0


def test_non_cpu_zones_do_not_count_as_cpu(tmp_path):
    zones = {"cpu-0-0-0": 40000, "gpuss-0": 90000, "cpufreq-bogus": 95000, "skin-msm-therm": 31000}
    thermal = system.read_thermal(make_sysfs(tmp_path, zones))
    assert thermal["cpu_c"] == 40.0
    assert thermal["max_c"] == 95.0


def test_missing_thermal_root(tmp_path):
    thermal = system.read_thermal(tmp_path / "missing")
    assert thermal["zones"] == [] and thermal["cpu_c"] is None and thermal["max_c"] is None


@pytest.mark.parametrize(
    ("zone_type", "cpu"),
    [("cpu-0-0-0", True), ("cpuss-1-1", True), ("cpu0", True), ("CPU1", True), ("cpu", True), ("cpu-thermal", True), ("cpu_thermal", True),
     ("gpuss-0", False), ("cpufreq", False), ("camera-0", False)],
)
def test_is_cpu_zone(zone_type, cpu):
    assert system.is_cpu_zone(zone_type) is cpu


async def test_device_status_reports_clusters_and_skin(cfg, tmp_path, monkeypatch):
    zones = dict(SM8750_IDLE)
    root = make_sysfs(tmp_path, zones)
    monkeypatch.setattr(system, "THERMAL_ROOT", root)
    monkeypatch.setattr(tools, "read_thermal", lambda: system.read_thermal(root))

    async def battery():
        return {"source": "sysfs", "percentage": 97, "temperature": 28.9, "status": "Charging"}

    monkeypatch.setattr(tools, "battery_status", battery)
    summary = await tools.run_tool("device_status", {}, cfg, None)
    assert summary["cpu_max_c"] == 35.3
    assert summary["cpu_max_zone"] == "cpu-0-0-0"
    assert summary["cpu_clusters"]["0"]["max_c"] == 35.3
    assert summary["skin_c"] == 29.4
    assert summary["battery"] == {"percent": 97, "temp_c": 28.9, "status": "Charging"}
    assert summary["max_c"] == 62.7  # pmih010x_lite_tz is a valid, non-CPU sensor


async def test_battery_prefers_sysfs_over_hanging_termux_api(tmp_path, monkeypatch):
    supply = tmp_path / "battery"
    supply.mkdir()
    (supply / "capacity").write_text("88\n")
    (supply / "status").write_text("Discharging\n")
    (supply / "temp").write_text("301\n")
    real_path = Path

    def fake_path(value):
        if str(value) == "/sys/class/power_supply/battery":
            return supply
        return real_path(value)

    monkeypatch.setattr(system, "Path", fake_path)
    monkeypatch.setattr(system.shutil, "which", lambda name: "/usr/bin/termux-battery-status")

    async def hang(*args, **kwargs):
        raise AssertionError("termux-battery-status must not be called when sysfs works")

    monkeypatch.setattr(system.asyncio, "create_subprocess_exec", hang)
    system._cache = (0.0, {})
    started = time.monotonic()
    result = await system.battery_status()
    assert time.monotonic() - started < 1
    assert result["percentage"] == 88 and result["temperature"] == 30.1
    assert result["source"] == "sysfs"
    system._cache = (0.0, {})


async def test_battery_falls_back_when_sysfs_missing(tmp_path, monkeypatch):
    real_path = Path

    def fake_path(value):
        if str(value) == "/sys/class/power_supply/battery":
            return tmp_path / "nope"
        return real_path(value)

    monkeypatch.setattr(system, "Path", fake_path)
    monkeypatch.setattr(system.shutil, "which", lambda name: None)
    system._cache = (0.0, {})
    result = await system.battery_status()
    assert result == {"source": "sysfs"}
    system._cache = (0.0, {})
