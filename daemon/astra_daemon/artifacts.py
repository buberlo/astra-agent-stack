"""Bounded, read-only snapshots for automatic canvas previews."""

import base64
import errno
import os
import stat
from contextlib import ExitStack

from .workspace_index import EXCLUDED, eligible

MAX_BYTES = 512 * 1024


def allowed(path):
    return all(part and eligible(part) and not part.lower().endswith(EXCLUDED)
               for part in path.split("/")) and "\0" not in path


class ArtifactHistory:
    """Last two distinct tool writes per chat and path, confined to the event loop."""

    def __init__(self):
        self.files = {}

    def record(self, task_id, path, content):
        if not allowed(path) or "\0" in content:
            return
        key = (task_id, path)
        current, previous = self.files.pop(key, (None, None))
        self.files[key] = (content, previous if current == content else current)
        if len(self.files) > 4:
            del self.files[next(iter(self.files))]

    def attach(self, task_id, data):
        if data["is_binary"]:
            return
        current, previous = self.files.get((task_id, data["path"]), (None, None))
        if current == data["content"] and previous is not None:
            data["previous_content"] = previous


def open_part(directory, part, flags):
    try:
        return os.open(part, flags | os.O_NOFOLLOW, dir_fd=directory)
    except OSError as exc:
        if exc.errno == errno.ELOOP:
            raise PermissionError("Symlinks are not permitted") from exc
        if exc.errno == errno.ENOTDIR:
            # Linux also reports ENOTDIR for O_DIRECTORY on a symlink.
            if stat.S_ISLNK(os.stat(part, dir_fd=directory, follow_symlinks=False).st_mode):
                raise PermissionError("Symlinks are not permitted") from exc
            raise FileNotFoundError("Not a directory") from exc
        if exc.errno == errno.ENAMETOOLONG:
            raise ValueError("Path component too long") from exc
        raise


def snapshot(workspace, path):
    if not path:
        raise ValueError("Path required")
    if not allowed(path):
        raise PermissionError("File excluded from preview")
    parts = path.split("/")

    # Pin every directory so a concurrent rename cannot redirect a checked path.
    flags = os.O_RDONLY | os.O_NOFOLLOW
    with ExitStack() as stack:
        directory = os.open(workspace.root, flags | os.O_DIRECTORY)
        stack.callback(os.close, directory)
        for part in parts[:-1]:
            directory = open_part(directory, part, os.O_RDONLY | os.O_DIRECTORY)
            stack.callback(os.close, directory)
        fd = open_part(directory, parts[-1], os.O_RDONLY | os.O_NONBLOCK)
        stack.callback(os.close, fd)
        info = os.fstat(fd)
        if not stat.S_ISREG(info.st_mode):
            raise ValueError("Expected regular file")
        with os.fdopen(fd, "rb", closefd=False) as stream:
            data = stream.read(MAX_BYTES + 1)
    if len(data) > MAX_BYTES:
        raise ValueError("Preview limit is 512 KiB")

    image = path.lower().endswith((".png", ".jpg", ".jpeg", ".webp"))
    if image:
        if not (data.startswith((b"\x89PNG\r\n\x1a\n", b"\xff\xd8\xff")) or
                (data.startswith(b"RIFF") and data[8:12] == b"WEBP")):
            raise ValueError("Invalid image")
        content = base64.b64encode(data).decode("ascii")
    else:
        if b"\0" in data:
            raise ValueError("Unsupported binary file")
        content = data.decode("utf-8")
    return dict(path=path, mtime=info.st_mtime, size_bytes=len(data),
                is_binary=image, content=content, truncated=False)
