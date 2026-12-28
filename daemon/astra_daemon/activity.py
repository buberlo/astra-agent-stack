"""Per-turn telemetry. Streaming deltas approximate tokens until usage arrives."""

import math
import time


def tool_target(arguments):
    if not isinstance(arguments, dict):
        return ""
    for key in ("path", "project_dir", "command", "pattern"):
        value = arguments.get(key)
        if isinstance(value, str) and value.strip():
            value = " ".join(value.split())
            if key in ("path", "project_dir"):
                value = value.rstrip("/").rsplit("/", 1)[-1]
            return value if len(value) <= 48 else value[:47] + "…"
    return ""


class TurnActivity:
    def __init__(self, seq):
        self.state = dict(seq=seq, started_at=time.time(), phase="prefill", step=0, tools=0,
                          completion_tokens=0, estimated=False, tok_per_sec=0)
        self.total = 0
        self.approximate = False
        self.first = None

    def update(self, kind, data):
        state = self.state
        state["seq"] = data["seq"]
        phase = data.get("phase")
        if kind == "step" and phase == "llm_request":
            self.first = None
            state.update(step=state["step"] + 1, phase="thinking" if state["tools"] else "prefill",
                         tok_per_sec=0)
        elif kind == "step" and phase in ("thinking", "finalizing", "executing_tools"):
            state["phase"] = "finalizing" if phase == "finalizing" else "thinking"
        elif kind == "tool_call":
            state.update(phase="tool_running", active_tool=data["name"],
                         active_tool_target=tool_target(data["arguments"]), tools=state["tools"] + 1)
        elif kind == "tool_result":
            state.update(phase="thinking", active_tool=None, active_tool_target=None)
        elif kind == "metrics":
            count = data.get("completion_tokens") or 0
            if isinstance(count, int) and count > 0:
                state["completion_tokens"] = self.total + count
            else:
                self.approximate = state["estimated"]
            self.total = state["completion_tokens"]
            state["estimated"] = self.approximate
            rate = data.get("gen_tok_per_sec")
            if isinstance(rate, (int, float)) and math.isfinite(rate) and rate > 0:
                state["tok_per_sec"] = rate
        if kind == "token" or data.get("tool_chunks"):
            now = time.monotonic()
            if self.first is None:
                self.first = now
            state["phase"] = "generating" if data.get("channel") == "content" else "thinking"
            state["completion_tokens"] += data.get("tool_chunks", 1)
            state["estimated"] = True
            seconds = now - self.first
            if seconds >= 0.25:
                state["tok_per_sec"] = round((state["completion_tokens"] - self.total - 1) / seconds, 1)
        return state.copy()
