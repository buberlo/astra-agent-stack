"""Resumable single-file and manifest downloads for the Termux download-model command."""
import hashlib
import json
import os
import re
import subprocess
import sys
import time
from pathlib import Path
from urllib.parse import urlsplit

from .model_storage import (check_disk_space, check_folder, file_info, regular_file,
                            publish_file, remove_file, shard_paths, usable_bytes, valid_shard)
from .models_catalog import CATALOG_INFO


def read_manifest(mid, manifest):
    if not re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9_.-]*", mid) or "__" in mid:
        raise ValueError("Invalid model ID")
    with regular_file(manifest) as stream:
        files = json.load(stream)
    if not isinstance(files, list) or not files:
        raise ValueError("Expected a non-empty file array")
    names = set()
    for item in files:
        if not isinstance(item, dict):
            raise ValueError("Invalid shard")
        url = item.get("url")
        if not isinstance(url, str) or not url.startswith("https://") or re.search(r"[\s\x00-\x1f\\?#]", url):
            raise ValueError("Invalid shard URL")
        parsed = urlsplit(url)
        name = parsed.path.split("/")[-1]
        if (not parsed.hostname or parsed.username is not None or name in names
                or not re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9_.-]*\.gguf(?:_file)?", name)):
            raise ValueError("Unsafe or duplicate shard name")
        names.add(name)
        if (type(item.get("size_bytes")) is not int or item["size_bytes"] < 4
                or item.get("role") not in ("primary", "shard")
                or not isinstance(item.get("sha256"), str)
                or not re.fullmatch("[0-9a-fA-F]{64}", item["sha256"])):
            raise ValueError("Invalid shard metadata")
    if sum(f["role"] == "primary" for f in files) != 1:
        raise ValueError("Expected exactly one primary shard")
    return files


def digest(path):
    with regular_file(path) as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def transfer(part, url, have, progress):
    # curl reopens only our pinned descriptor, even if the filename is swapped.
    with regular_file(part, writable=True) as stream:
        fd = stream.fileno()
        if os.fstat(fd).st_size != have:
            raise ValueError("Partial download changed")
        previous, stamp = have, time.monotonic()
        with subprocess.Popen(["curl", "--proto", "=https", "-fsSL", "--continue-at", "-",
                               url, "-o", f"/proc/self/fd/{fd}"], pass_fds=(fd,)) as proc:
            while True:
                try:
                    code = proc.wait(timeout=1)
                    break
                except subprocess.TimeoutExpired:
                    current, now = os.fstat(fd).st_size, time.monotonic()
                    speed = (current - previous) / (now - stamp) / 2**20
                    progress(current, f"{current / 2**30:.2f} GiB · {speed:.1f} MiB/s")
                    previous, stamp = current, now
            if code:
                raise ValueError(f"curl failed with exit code {code}")


def download(folder, mid, manifest):
    files = read_manifest(mid, manifest)
    check_folder(folder)
    folder.mkdir(parents=True, exist_ok=True)
    total = sum(f["size_bytes"] for f in files)
    remaining = done = 0
    plan = []
    for item, dest in zip(files, shard_paths(folder, mid, files)):
        part = Path(f"{dest}.part")
        if item["role"] == "primary":
            primary = dest
        size = item["size_bytes"]
        have = usable_bytes(part, size)
        present = valid_shard(dest, item) and digest(dest) == item["sha256"].lower()
        need = 0 if present else size - have
        remaining += need
        plan.append((item, dest, part, present, need))
    check_disk_space(folder, remaining)

    def progress(current, message, final=False):
        pct = 100 if final else min(99, (done + current) * 100 // total)
        print(f"ASTRA_PROGRESS|model-download|{pct}|{mid}: Shard {index}/{len(files)} · "
              f"{current * 100 // size}% ({message})", flush=True)

    for index, (item, dest, part, present, need) in enumerate(plan, 1):
        size = item["size_bytes"]
        check_folder(folder)
        have = usable_bytes(part, size)
        valid = valid_shard(dest, item)
        if present and not valid:
            raise ValueError(f"Shard changed: {dest.name}")
        remaining -= need
        if not present:
            if not have:
                remove_file(part)
            if have < size:
                progress(have, "Resuming" if have else "Starting")
                check_disk_space(folder, remaining + size - have)
                transfer(part, item["url"], have, progress)
            if not valid_shard(part, item):
                raise ValueError(f"Invalid GGUF or size mismatch: {part.name}")
            progress(size, "Verifying SHA-256")
            if digest(part) != item["sha256"].lower():
                remove_file(part)
                raise ValueError(f"SHA-256 mismatch: {part.name}")
            publish_file(part, dest)
        progress(size, "SHA-256 OK", index == len(files))
        done += size
    print(f"ASTRA_MODEL_PATH|{mid}|{primary}")


def download_one(folder, mid, url, expected):
    if not re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9_.-]*", mid) or "__" in mid:
        raise ValueError("Invalid model ID")
    parsed = urlsplit(url)
    if parsed.scheme != "https" or not parsed.hostname or not parsed.path.endswith(".gguf"):
        raise ValueError("Invalid model URL")
    check_folder(folder)
    folder.mkdir(parents=True, exist_ok=True)
    entry = CATALOG_INFO.get(mid, {})
    if entry.get("files"):
        raise ValueError("Use download-multi for this model")
    item = entry if url == entry.get("url") else {"url": url}
    if item.get("sha256"):
        expected = item["sha256"]
    dest, = shard_paths(folder, mid, [item])
    part = Path(f"{dest}.part")
    total = item.get("size_bytes") or 0

    def progress(current, message, final=False):
        pct = 100 if final else min(99, current * 100 // total) if total else 0
        print(f"ASTRA_PROGRESS|model-download|{pct}|{mid}: {message}", flush=True)

    progress(0, "Starting download")
    file_info(part)
    if valid_shard(dest, item):
        if not expected or digest(dest) == expected:
            progress(0, f"Already present: {dest}", True)
            print(f"ASTRA_MODEL_PATH|{mid}|{dest}")
            return
        print("SHA-256 mismatch for existing file, re-downloading")
    if not total:
        head = subprocess.run(["curl", "--proto", "=https", "-fsI", "-L", url],
                              stdout=subprocess.PIPE, text=True)
        if not head.returncode:
            for line in head.stdout.splitlines():
                if line.startswith("HTTP/"):
                    total = 0
                elif match := re.fullmatch(r"content-length:\s*(\d+)\s*", line, re.I):
                    total = int(match[1])
    have = usable_bytes(part, total)
    if not have:
        remove_file(part)
    if not total or have < total:
        try:
            check_disk_space(folder, max(0, total - have))
        except ValueError as exc:
            print(exc)
            sys.exit(3)
        transfer(part, url, have, progress)
    actual, valid = file_info(part)
    if not valid:
        raise ValueError("Invalid GGUF download")
    if total and actual != total:
        print(f"GGUF size mismatch: expected {total} bytes, received {actual}. Retry the download.")
        sys.exit(1)
    if expected:
        progress(actual, "Verifying SHA-256...")
        checksum = digest(part)
        if checksum != expected:
            print(f"SHA-256 mismatch: expected {expected} got {checksum}")
            remove_file(part)
            sys.exit(4)
        progress(actual, "SHA-256 OK")
    publish_file(part, dest)
    progress(actual, f"Complete: {dest}", True)
    print(f"ASTRA_MODEL_PATH|{mid}|{dest}")


if __name__ == "__main__":
    try:
        if len(sys.argv) == 5:
            download_one(Path(sys.argv[1]), *sys.argv[2:])
        else:
            download(Path(sys.argv[1]), sys.argv[2], Path(sys.argv[3]))
    except (OSError, ValueError) as exc:
        sys.exit(str(exc))
