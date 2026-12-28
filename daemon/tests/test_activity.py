from astra_daemon.activity import TurnActivity, tool_target


def test_turn_phases_counts_and_rate(monkeypatch):
    clock = iter([10, 10.5, 11])
    monkeypatch.setattr("astra_daemon.activity.time.monotonic", lambda: next(clock))
    turn = TurnActivity(14)
    first = turn.update("step", dict(seq=15, phase="llm_request"))
    assert first["phase"] == "prefill" and first["step"] == 1
    assert turn.update("token", dict(seq=16, channel="reasoning"))["phase"] == "thinking"
    streamed = turn.update("token", dict(seq=17, channel="content"))
    assert streamed["phase"] == "generating" and streamed["estimated"]
    assert streamed["completion_tokens"] == 2 and streamed["tok_per_sec"] == 2
    measured = turn.update("metrics", dict(seq=18, completion_tokens=7, gen_tok_per_sec=19.4))
    assert not measured["estimated"] and measured["tok_per_sec"] == 19.4
    tool = turn.update("tool_call", dict(seq=19, name="write_file", arguments={"path": "src/Main.java"}))
    assert (tool["active_tool"], tool["active_tool_target"], tool["tools"]) == ("write_file", "Main.java", 1)
    assert turn.update("tool_result", dict(seq=20))["active_tool"] is None
    second = turn.update("step", dict(seq=21, phase="llm_request"))
    assert second["step"] == 2 and second["phase"] == "thinking" and not second["tok_per_sec"]
    assert turn.update("step", dict(seq=22, phase="thinking", tool_chunks=3))["completion_tokens"] == 10
    assert turn.update("metrics", dict(seq=23, completion_tokens=4))["completion_tokens"] == 11
    assert first["completion_tokens"] == 0 and tool["phase"] == "tool_running"


def test_tool_preview():
    assert tool_target({"project_dir": "projects/astra/"}) == "astra"
    assert tool_target({"command": "javac  \n Main.java"}) == "javac Main.java"
    assert tool_target({"command": "x" * 100}) == "x" * 47 + "…"
    assert tool_target({"content": "private", "raw": "bad input"}) == ""
