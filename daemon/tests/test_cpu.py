import pytest

from astra_daemon import tools
from astra_daemon.system import read_cpu


def write_core(root, index, maximum, cap, current=None):
    freq = root / f"cpu{index}" / "cpufreq"
    freq.mkdir(parents=True)
    (freq / "cpuinfo_max_freq").write_text(str(maximum))
    (freq / "scaling_max_freq").write_text(str(cap))
    if current is not None:
        (freq / "scaling_cur_freq").write_text(str(current))


async def test_locked_cpu_status(tmp_path, monkeypatch, astra_client, cfg):
    for i in range(6):
        write_core(tmp_path, i, 3532800, 1363200, 800000)
    for i in (6, 7):
        write_core(tmp_path, i, 4320000, 1017600)
    monkeypatch.setattr(tools, "read_cpu", lambda: read_cpu(tmp_path))

    response = await astra_client.get("/api/status")
    cpu = (await response.json())["system"]["cpu"]
    little, big = cpu["clusters"]
    assert little["cpus"] == list(range(6))
    assert little["scaling_cur_khz"] == 800000
    assert big["cpus"] == [6, 7]
    assert big["scaling_cur_khz"] is None
    assert little["cap_ratio"] == pytest.approx(1363200 / 3532800, abs=0.0001)
    assert big["cap_ratio"] == pytest.approx(1017600 / 4320000, abs=0.0001)
    assert round(cpu["cap_ratio"], 2) == 0.31
    assert cpu["throttled"] is True
    summary = await tools.run_tool("device_status", {}, cfg, None)
    assert summary["cpu"] == {"cap_ratio": cpu["cap_ratio"], "throttled": True}


@pytest.mark.parametrize("cap, throttled", [(1000, False), (600, False), (599, True)])
def test_cpu_cap_ignores_idle_frequency(tmp_path, cap, throttled):
    write_core(tmp_path, 0, 1000, cap, 100)
    cpu = read_cpu(tmp_path)
    assert cpu["cap_ratio"] == cap / 1000
    assert cpu["throttled"] is throttled


def test_unavailable_cpu(tmp_path):
    unknown = {"clusters": [], "cap_ratio": None, "throttled": False}
    assert read_cpu(tmp_path / "missing") == unknown
    write_core(tmp_path, 0, 0, 500)
    write_core(tmp_path, 1, 1000, "invalid")
    (tmp_path / "cpu2" / "cpufreq" / "cpuinfo_max_freq").mkdir(parents=True)
    assert read_cpu(tmp_path) == unknown
