from __future__ import annotations

import asyncio
import json
import logging
from typing import Any

import aiohttp

from .config import DaemonConfig
from .db import TaskStore
from .tools import parse_tool_calls, run_tool, tool_call_args, tool_call_name, tool_specs

logger = logging.getLogger(__name__)


class AgentWorker:
    def __init__(self, cfg: DaemonConfig, store: TaskStore) -> None:
        self.cfg = cfg
        self.store = store
        self._cancelled: set[str] = set()

    def cancel(self, task_id: str) -> None:
        self._cancelled.add(task_id)

    async def run_task(self, task_id: str, prompt: str, max_turns: int = 8) -> None:
        self.store.update_task_status(task_id, "running")
        messages: list[dict[str, Any]] = [
            {
                "role": "system",
                "content": (
                    "You are Astra Agent, a helpful on-device assistant on a RedMagic Astra tablet. "
                    "Use tools when needed. Be concise."
                ),
            },
            {"role": "user", "content": prompt},
        ]
        tools = tool_specs()
        final_answer = ""

        try:
            for turn in range(max_turns):
                if task_id in self._cancelled:
                    self.store.update_task_status(task_id, "cancelled")
                    return

                async with aiohttp.ClientSession() as session:
                    payload = {
                        "model": "local",
                        "messages": messages,
                        "tools": tools,
                        "stream": True,
                    }
                    url = f"{self.cfg.llama_server_url}/v1/chat/completions"
                    async with session.post(url, json=payload, timeout=aiohttp.ClientTimeout(total=600)) as resp:
                        if resp.status != 200:
                            body = await resp.text()
                            raise RuntimeError(f"llama-server error {resp.status}: {body[:500]}")

                        assistant_msg: dict[str, Any] = {"role": "assistant", "content": "", "tool_calls": []}
                        delta_buf = ""

                        async for raw_line in resp.content:
                            line = raw_line.decode("utf-8", errors="ignore").strip()
                            if not line or not line.startswith("data:"):
                                continue
                            data_str = line[5:].strip()
                            if data_str == "[DONE]":
                                break
                            try:
                                chunk = json.loads(data_str)
                            except json.JSONDecodeError:
                                continue
                            choices = chunk.get("choices") or []
                            if not choices:
                                continue
                            delta = choices[0].get("delta") or {}
                            if delta.get("content"):
                                delta_buf += delta["content"]
                                self.store.append_event(
                                    task_id,
                                    "assistant_delta",
                                    {"delta": delta["content"]},
                                )
                            if delta.get("tool_calls"):
                                for tc in delta["tool_calls"]:
                                    idx = tc.get("index", 0)
                                    while len(assistant_msg["tool_calls"]) <= idx:
                                        assistant_msg["tool_calls"].append(
                                            {"id": "", "type": "function", "function": {"name": "", "arguments": ""}}
                                        )
                                    cur = assistant_msg["tool_calls"][idx]
                                    if tc.get("id"):
                                        cur["id"] = tc["id"]
                                    fn = tc.get("function") or {}
                                    if fn.get("name"):
                                        cur["function"]["name"] += fn["name"]
                                    if fn.get("arguments"):
                                        cur["function"]["arguments"] += fn["arguments"]

                        assistant_msg["content"] = delta_buf
                        if not assistant_msg["tool_calls"]:
                            assistant_msg.pop("tool_calls", None)

                        messages.append(assistant_msg)
                        self.store.append_event(task_id, "assistant_message", assistant_msg)

                        tool_calls = parse_tool_calls(assistant_msg)
                        if not tool_calls:
                            final_answer = delta_buf
                            break

                        for call in tool_calls:
                            name = tool_call_name(call)
                            args = tool_call_args(call)
                            self.store.append_event(task_id, "tool_call", {"name": name, "arguments": args})
                            result = await run_tool(name, args)
                            self.store.append_event(task_id, "tool_result", {"name": name, "result": result})
                            messages.append(
                                {
                                    "role": "tool",
                                    "tool_call_id": call.get("id", name),
                                    "content": json.dumps(result),
                                }
                            )
            else:
                final_answer = messages[-1].get("content", "") if messages else ""

            self.store.update_task_status(task_id, "completed", result=final_answer)
            self.store.append_event(task_id, "completed", {"answer": final_answer})
        except Exception as exc:  # noqa: BLE001
            logger.exception("task failed")
            self.store.update_task_status(task_id, "failed", error=str(exc))
            self.store.append_event(task_id, "error", {"error": str(exc)})