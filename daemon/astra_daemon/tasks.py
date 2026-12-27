from __future__ import annotations

import asyncio
import json
import logging
import time

import aiohttp

from .events import Broker
from .tools import run_tool, tool_specs

logger = logging.getLogger(__name__)


class AgentWorker:
    def __init__(self, cfg, store, llama):
        self.cfg, self.store, self.llama = cfg, store, llama
        self.broker = Broker()
        self.active = {}

    def continue_task(self, task_id, content, **options):
        turn = self.store.continue_task(task_id, content)
        self.start(task_id, turn, **options)
        return turn

    def start(self, task_id, turn, max_turns=8, temperature=0.3):
        seq = self.store.last_seq(task_id)

        def emit(kind, **fields):
            nonlocal seq
            seq += 1
            data = dict(seq=seq, task_id=task_id, turn=turn, ts=time.time(), **fields)
            if kind != "token":
                self.store.append_event(task_id, kind, data)
            self.broker.publish(task_id, seq, kind, data, remember=kind == "token")

        task = asyncio.create_task(self.run_task(task_id, turn, max_turns, temperature, emit))
        self.active[task_id] = task

        def finish(future):
            if self.active.get(task_id) is future:
                self.active.pop(task_id)
                # Also handles cancellation before the coroutine's first instruction.
                if future.cancelled():
                    emit("done", status="cancelled", answer="", total_turns=turn)

        task.add_done_callback(finish)

    async def cancel_task(self, task_id):
        task = self.active.get(task_id)
        if not task or not task.cancel():
            return False
        await asyncio.gather(task, return_exceptions=True)
        return True

    def history(self, task_id):
        system = (
            self.store.get_task(task_id)["system_prompt"]
            or "You are Astra, an on-device assistant. Use tools when needed. Be concise."
        )
        messages = [{"role": "system", "content": system}]
        for row in self.store.messages(task_id):
            msg = {"role": row["role"], "content": row["content"]}
            for field in ("tool_calls", "tool_call_id", "name"):
                if row[field]:
                    msg[field] = row[field]
            messages.append(msg)
        return messages

    async def run_task(self, task_id, turn, max_turns, temperature, emit):
        try:
            messages = self.history(task_id)
            for _ in range(max_turns):
                emit("step", phase="llm_request", message="Requesting completion")
                assistant = await self.complete(messages, temperature, emit)
                messages.append(assistant)
                calls = assistant.get("tool_calls", [])
                if not calls:
                    emit("step", phase="finalizing", message="Saving answer")
                    self.store.add_message(task_id, turn, assistant)
                    emit("done", status="completed", answer=assistant["content"], total_turns=turn)
                    return
                for index, call in enumerate(calls, 1):
                    fn = call["function"]
                    name = fn["name"]
                    args = json.loads(fn["arguments"] or "{}")
                    info = {"name": name, "call_id": call["id"]}
                    emit("step", phase="executing_tools", message=f"Calling {name} ({index}/{len(calls)})")
                    emit("tool_call", **info, arguments=args)
                    start = time.monotonic()
                    result = await run_tool(name, args, self.cfg, self.llama)
                    emit(
                        "tool_result",
                        **info,
                        ok="error" not in result,
                        duration_ms=int((time.monotonic() - start) * 1000),
                        result=result,
                    )
                    messages.append(
                        {
                            "role": "tool",
                            "name": name,
                            "tool_call_id": call["id"],
                            "content": json.dumps(result),
                        }
                    )
                # Never leave unmatched tool calls in the next turn after cancellation.
                for msg in messages[-len(calls) - 1 :]:
                    self.store.add_message(task_id, turn, msg)
            raise RuntimeError("Tool iteration limit reached")
        except Exception as exc:
            logger.exception("Task failed")
            code = "llama_unreachable" if isinstance(exc, (aiohttp.ClientError, TimeoutError)) else "internal"
            if "context" in str(exc).lower():
                code = "context_exceeded"
            elif isinstance(exc, json.JSONDecodeError):
                code = "tool_error"
            emit("error", code=code, message=str(exc) or type(exc).__name__)

    async def complete(self, messages, temperature, emit):
        payload = {
            "model": "local",
            "messages": messages,
            "tools": tool_specs(),
            "stream": True,
            "stream_options": {"include_usage": True},
            "temperature": temperature,
            "chat_template_kwargs": {"enable_thinking": self.cfg.enable_thinking},
        }
        if self.cfg.default_max_tokens:
            payload["max_tokens"] = self.cfg.default_max_tokens
        url = f"{self.cfg.llama_server_url}/v1/chat/completions"
        msg = {"role": "assistant", "content": ""}
        calls = {}
        usage, timings = {}, {}
        start = time.monotonic()
        first = None
        finished = False
        async with self.llama.session.post(
            url, json=payload, timeout=aiohttp.ClientTimeout(total=600)
        ) as resp:
            if resp.status != 200:
                raise RuntimeError(f"llama-server {resp.status}: {(await resp.text())[:500]}")
            async for line in resp.content:
                if not line.startswith(b"data:"):
                    continue
                raw = line[5:].strip()
                if raw == b"[DONE]":
                    finished = True
                    break
                chunk = json.loads(raw)
                if "error" in chunk:
                    raise RuntimeError(str(chunk["error"]))
                usage.update(chunk.get("usage") or {})
                timings.update(chunk.get("timings") or {})
                for choice in chunk.get("choices") or []:
                    finished |= bool(choice.get("finish_reason"))
                    delta = choice.get("delta") or {}
                    for field, channel in (("content", "content"), ("reasoning_content", "reasoning")):
                        if text := delta.get(field):
                            first = first or time.monotonic()
                            if field not in msg:
                                emit("step", phase="thinking", message="Reasoning")
                            msg[field] = msg.get(field, "") + text
                            emit("token", delta=text, channel=channel)
                    for part in delta.get("tool_calls") or []:
                        first = first or time.monotonic()
                        idx = part.get("index", 0)
                        call = calls.setdefault(
                            idx,
                            {
                                "id": f"call_{idx}",
                                "type": "function",
                                "function": {"name": "", "arguments": ""},
                            },
                        )
                        if part.get("id"):
                            call["id"] = part["id"]
                        for key in ("name", "arguments"):
                            call["function"][key] += (part.get("function") or {}).get(key) or ""
        if not finished:
            raise RuntimeError("Completion stream ended prematurely")
        if calls:
            msg["tool_calls"] = [calls[i] for i in sorted(calls)]
        if timings.get("predicted_per_second"):
            self.llama.state.tok_per_sec = timings["predicted_per_second"]
        emit(
            "metrics",
            prompt_tokens=usage.get("prompt_tokens", timings.get("prompt_n", 0)),
            completion_tokens=usage.get("completion_tokens", timings.get("predicted_n", 0)),
            prompt_tok_per_sec=timings.get("prompt_per_second", 0),
            gen_tok_per_sec=timings.get("predicted_per_second", 0),
            ttft_ms=int(((first or time.monotonic()) - start) * 1000),
            elapsed_ms=int((time.monotonic() - start) * 1000),
        )
        return msg
