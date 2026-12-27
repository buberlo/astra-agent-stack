import asyncio
import os
import time

from aiohttp import web

from .events import send


class Tail:
    def __init__(self, path, tail):
        self.path, self.tail = path, tail
        self.inode = None
        self.offset = 0
        self.pending = b""

    def read(self):
        try:
            with self.path.open("rb") as f:
                st = os.fstat(f.fileno())
                first = self.inode is None
                if self.inode != st.st_ino or st.st_size < self.offset:
                    self.inode = st.st_ino
                    self.pending = b""
                    self.offset = 0
                if first:
                    self.offset = st.st_size
                    found = 0
                    while self.offset and self.tail and found <= self.tail:
                        n = min(65536, self.offset)
                        self.offset -= n
                        f.seek(self.offset)
                        found += f.read(n).count(b"\n")
                f.seek(self.offset)
                data = self.pending + f.read(-1 if first else 65536)
                self.offset = f.tell()
        except FileNotFoundError:
            if self.inode is None:
                self.inode = -1
            return []
        lines = data.split(b"\n")
        self.pending = lines.pop()
        if first:
            lines = lines[-self.tail :] if self.tail else []
        return [line.rstrip(b"\r").decode(errors="replace") for line in lines]


async def stream_logs(request, root):
    source = request.query.get("source", "daemon")
    tail = min(2000, max(0, int(request.query.get("tail", 100))))
    readers = {
        name: Tail(root / file, tail)
        for name, file in (("daemon", "daemon.log"), ("llama", "llama-server.log"))
        if source in (name, "all")
    }
    if not readers:
        raise web.HTTPBadRequest()
    response = web.StreamResponse(headers={"Content-Type": "text/event-stream", "Cache-Control": "no-cache"})
    await response.prepare(request)
    last = time.monotonic()
    seq = 0
    try:
        while request.transport and not request.transport.is_closing():
            for name, reader in readers.items():
                for line in await asyncio.to_thread(reader.read):
                    seq += 1
                    await send(response, seq, "log", {"source": name, "line": line, "ts": time.time()})
                    last = time.monotonic()
            if time.monotonic() - last >= 15:
                await response.write(b": keepalive\n\n")
                last = time.monotonic()
            await asyncio.sleep(0.5)
    except ConnectionResetError:
        pass
    return response
