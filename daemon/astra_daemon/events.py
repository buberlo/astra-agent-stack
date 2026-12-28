"""Single-event-loop fan-out with bounded replay and slow-reader eviction."""

import asyncio
import json
from collections import OrderedDict, defaultdict, deque
from contextlib import contextmanager

from aiohttp import web


class Broker:
    def __init__(self):
        self.subscribers = defaultdict(set)
        self.recent = OrderedDict()

    def publish(self, key, seq, kind, data, remember=True):
        frame = (seq, kind, data)
        if remember:
            if key not in self.recent:
                self.recent[key] = deque(maxlen=2048)
            self.recent.move_to_end(key)
            if len(self.recent) > 32:
                self.recent.popitem(last=False)
            self.recent[key].append(frame)
        for queue in tuple(self.subscribers.get(key, ())):
            if queue.full():
                self.subscribers[key].discard(queue)
                queue.get_nowait()
                queue.put_nowait(None)
            else:
                queue.put_nowait(frame)

    @contextmanager
    def subscribe(self, key):
        queue = asyncio.Queue(2048)
        self.subscribers[key].add(queue)
        try:
            yield queue
        finally:
            self.subscribers[key].discard(queue)
            if not self.subscribers[key]:
                del self.subscribers[key]


async def send(response, seq, kind, data):
    await response.write(f"id: {seq}\nevent: {kind}\ndata: {json.dumps(data)}\n\n".encode())


async def stream(request, broker, key, store, job=False):
    after = max(0, int(request.query.get("after", 0)), int(request.headers.get("Last-Event-ID", 0)))
    follow = not job and request.query.get("follow") == "1"
    response = web.StreamResponse(headers={"Content-Type": "text/event-stream", "Cache-Control": "no-cache"})
    # Subscribe and take the replay snapshot without yielding between them.
    with broker.subscribe(key) as queue:
        row = store.job(key) if job else store.get_task(key)
        if not row:
            raise web.HTTPNotFound()
        frames = list(broker.recent.get(key, ()))
        if job:
            if row["status"] != "running" and not any(kind == "done" and seq > after for seq, kind, _ in frames):
                # Finished job without a remembered done frame (daemon restart, or the row was
                # updated just before the frame went out): number it past the client's cursor.
                last = max([after, *(f[0] for f in frames)])
                frames.append((last + 1, "done", {"status": row["status"], "exit_code": row["exit_code"]}))
        else:
            frames.extend((e["seq"], e["type"], e["payload"]) for e in store.events_since(key, after))
        try:
            await response.prepare(request)
            for seq, kind, data in sorted(frames, key=lambda f: f[0]):
                if seq > after:
                    await send(response, seq, kind, data)
            if not follow and row["status"] != "running":
                return response
            while request.transport and not request.transport.is_closing():
                try:
                    frame = await asyncio.wait_for(queue.get(), 15)
                except TimeoutError:
                    await response.write(b": keepalive\n\n")
                    continue
                if frame is None:
                    break
                seq, kind, data = frame
                if seq > after:
                    await send(response, seq, kind, data)
                if kind in ("done", "error") and not follow:
                    break
        except ConnectionResetError:
            pass
    return response
