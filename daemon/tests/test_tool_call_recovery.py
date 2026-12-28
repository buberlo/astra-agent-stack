from __future__ import annotations

import json

import pytest
from astra_daemon.tasks import normalize_stored_tool_call, parse_tool_call


def call(name="read_file", arguments="{}", call_id="call_1"):
    fn = {}
    if name is not None:
        fn["name"] = name
    if arguments is not None:
        fn["arguments"] = arguments
    out = {"type": "function", "function": fn}
    if call_id is not None:
        out["id"] = call_id
    return out


@pytest.mark.parametrize(
    "arguments, expected",
    [
        ('{"path": "a.txt"}', {"path": "a.txt"}),
        ("", {}),
        ("   ", {}),
        (None, {}),
        ({"path": "b.txt"}, {"path": "b.txt"}),
    ],
)
def test_parse_valid_arguments(arguments, expected):
    name, call_id, args, shown, error = parse_tool_call(call(arguments=arguments))
    assert (name, call_id, error) == ("read_file", "call_1", None)
    assert args == expected and shown == expected


@pytest.mark.parametrize(
    "arguments",
    ['{"path": "a.txt"', "{'path': 'a.txt'}", "not json", "[1, 2]", '"text"', "42"],
)
def test_parse_malformed_arguments_returns_error(arguments):
    name, call_id, args, shown, error = parse_tool_call(call(arguments=arguments))
    assert name == "read_file" and call_id == "call_1"
    assert args is None
    assert error and "tool arguments" in error.lower()
    assert shown == {"raw": arguments}


def test_parse_missing_name_and_id():
    name, call_id, args, shown, error = parse_tool_call(call(name=None, call_id=None))
    assert name == "unknown" and call_id is None and args is None
    assert error == "Tool call is missing a function name"
    name, _, _, _, error = parse_tool_call("garbage")
    assert name == "unknown" and error


def test_parse_truncates_long_raw_arguments():
    raw = "{" + "x" * 5000
    _, _, _, shown, error = parse_tool_call(call(arguments=raw))
    assert error and len(shown["raw"]) == 2000


async def replay(client, url):
    response = await client.get(url + "/stream")
    events = []
    async for line in response.content:
        if line.startswith(b"event: "):
            kind = line[7:].strip().decode()
        elif line.startswith(b"data: "):
            events.append((kind, json.loads(line[6:])))
    return events


async def test_malformed_tool_arguments_are_reported_to_model(astra_client):
    """A tool call with broken JSON must not fail the task; the model gets an error result."""
    c = astra_client
    resp = await c.post("/api/tasks", json={"prompt": "please bad_args now"})
    assert resp.status == 201
    task_id = (await resp.json())["task_id"]
    events = await replay(c, f"/api/tasks/{task_id}")
    kinds = [k for k, _ in events]
    assert "error" not in kinds, events
    assert kinds[-1] == "done"
    results = [d for k, d in events if k == "tool_result"]
    assert len(results) == 2
    assert results[0]["ok"] is False
    assert "Invalid JSON" in results[0]["result"]["error"]
    assert results[1]["ok"] is True
    calls = [d for k, d in events if k == "tool_call"]
    assert calls[0]["arguments"] == {"raw": '{"path": "notes.txt"'}

    task = await (await c.get(f"/api/tasks/{task_id}")).json()
    assert task["status"] == "completed"
    assert task["result"] == "Recovered after bad arguments."
    assistant = [m for m in task["messages"] if m["role"] == "assistant" and m["tool_calls"]]
    stored = assistant[0]["tool_calls"][0]["function"]["arguments"]
    assert json.loads(stored) == {"raw": '{"path": "notes.txt"'}
    tool_msgs = [m for m in task["messages"] if m["role"] == "tool"]
    assert tool_msgs[0]["tool_call_id"] == "call_bad"


@pytest.mark.parametrize(
    "arguments",
    ['{"x": NaN}', '{"x": Infinity}', '{"x": 1e999}', "[" * 100000 + "]" * 100000, "1" * 5000],
)
def test_parse_rejects_nonstandard_or_pathological_json(arguments):
    _, _, args, _, error = parse_tool_call(call(arguments=arguments))
    assert args is None and error


def test_parse_rejects_non_finite_object_arguments():
    _, _, args, shown, error = parse_tool_call(call(arguments={"x": float("nan")}))
    assert args is None and shown == {} and "NaN" in error


def test_normalize_stored_tool_call_makes_history_replayable():
    broken = call(name="", arguments="   ", call_id=None)
    name, call_id, _, shown, error = parse_tool_call(broken)
    normalize_stored_tool_call(broken, name, call_id, shown)
    assert broken["id"] is None
    assert broken["function"]["name"] == "unknown"
    assert json.loads(broken["function"]["arguments"]) == {}
    assert error

    blank = call(arguments="  ")
    name, call_id, args, shown, error = parse_tool_call(blank)
    assert args == {} and error is None
    normalize_stored_tool_call(blank, name, call_id, shown)
    assert blank["function"]["arguments"] == "{}"

    no_fn = {"id": "c9"}
    name, call_id, _, shown, error = parse_tool_call(no_fn)
    normalize_stored_tool_call(no_fn, name, call_id, shown)
    assert no_fn["function"] == {"name": "unknown", "arguments": "{}"}
