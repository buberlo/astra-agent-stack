import json

import pytest

from astra_daemon.app import ASTRA_KEY
from astra_daemon.tools import run_tool

EVENT = {"title": "Meeting", "start_iso": "2026-03-04T10:30:00Z"}


@pytest.mark.parametrize("action,params", [
    ("copy_clipboard", {"text": "Test"}),
    ("set_alarm", {"hour": 0, "minute": 59, "message": "Wake up"}),
    ("create_calendar_event", dict(EVENT, end_iso="2026-03-04T11:30:00+01:00")),
    ("open_url", {"url": "https://example.com:8443/path?q=test#end"}),
    ("share_text", {"text": "Message", "subject": "Hello"}),
])
async def test_proposes_once(cfg, action, params):
    events = []
    result = await run_tool("device_action", dict(action=action, params=params), cfg,
                            emit=lambda kind, **data: events.append((kind, data)))
    assert result["status"] == "proposed" and result["requires_user_tap"] is True
    assert result["summary"] and result["action_id"]
    assert events == [("device_action", dict(action=action, params=params, action_id=result["action_id"],
                                             summary=result["summary"]))]


@pytest.mark.parametrize("action,params", [
    ("shell", {}), ("copy_clipboard", {"text": " "}), ("share_text", {"text": True}),
    ("share_text", {"text": "a" * 10001}), ("share_text", {"text": "a", "subject": None}),
    ("set_alarm", {"hour": 0, "minute": 0, "message": "a" * 201}),
    ("set_alarm", {"hour": 0, "minute": 0, "skip_ui": True}),
    *(("set_alarm", {"hour": h, "minute": m}) for h, m in
      [(-1, 0), (24, 0), (0, 60), (1, -1), (True, 1), (0, False), (1.0, 0), (1, "1")]),
    ("create_calendar_event", dict(EVENT, title="")),
    ("create_calendar_event", dict(EVENT, start_iso="2026-02-29T12:00")),
    ("create_calendar_event", dict(EVENT, start_iso="2026-10-10")),
    ("create_calendar_event", dict(EVENT, end_iso="bad")),
    ("create_calendar_event", dict(EVENT, end_iso="2026-03-04T11:00:00+01:00")),
    ("create_calendar_event", dict(EVENT, description="a" * 2001)),
    ("create_calendar_event", dict(EVENT, start_iso="2026-03-04T10:30:00.000000002Z",
                                   end_iso="2026-03-04T10:30:00.000000001Z")),
    ("open_url", None),
    *(("open_url", {"url": url}) for url in [
        "file:///x", "javascript:alert(1)", "intent://x", "content://x", "data:text/plain,x",
        "tel:123", "mailto:a@b", "ftp://x", "custom://x", "https://", "http:///x", "http://:80",
        "https://bad host", "https://host\n", "\x00http://x", "http://x:65536", "https://x\\@evil",
        "https://x..y", "https://x/\u202e", "https://[v1.foo]", "https://x/%zz", "https://x:abc", "https://x@evil", "http://-x",
    ]),
])
async def test_rejected(cfg, action, params):
    result = await run_tool("device_action", dict(action=action, params=params), cfg,
                            emit=lambda *a, **kw: pytest.fail("Unsafe action emitted"))
    assert result["error"]


async def test_task_event_and_sse_replay(astra_client, monkeypatch):
    worker = astra_client.server.app[ASTRA_KEY].worker
    args = {"action": "set_alarm", "params": {"hour": 7, "minute": 30}}

    async def complete(messages, temperature, emit, max_tokens=None):
        if messages[-1]["role"] == "user":
            return {"role": "assistant", "content": "", "tool_calls": [
                {"id": "alarm", "function": {"name": "device_action", "arguments": json.dumps(args)}}
            ]}
        return {"role": "assistant", "content": "Tap Run"}

    monkeypatch.setattr(worker, "complete", complete)
    key = (await (await astra_client.post("/api/tasks", json={"prompt": "Wake me"})).json())["task_id"]
    path = f"/api/tasks/{key}"
    stream = await (await astra_client.get(path + "/stream")).text()
    task = await (await astra_client.get(path)).json()
    event, = [e["payload"] for e in task["events"] if e["type"] == "device_action"]
    assert event["summary"] == "Set alarm 07:30" and event["params"] == args["params"]
    assert event["action_id"] == json.loads(task["messages"][-2]["content"])["action_id"]
    assert stream.count("event: device_action") == 1
    replay = await (await astra_client.get(path + "/stream")).text()
    assert event["action_id"] in replay and replay.count("event: device_action") == 1
