"""Model discovery and shared download storage checks."""
import os
import re
import shutil
import stat
from contextlib import contextmanager
from pathlib import Path
from urllib.parse import urlsplit

from .models_catalog import CATALOG_INFO

SHARD = re.compile(r"(.+)-(\d{5})-of-(\d{5})")


def is_qwen4_offload_model(path: Path) -> bool:
    return "qwen4-35b-a3b" in path.name.lower()


def check_folder(folder):
    if folder.is_symlink():
        raise ValueError("Unsafe models directory")


@contextmanager
def regular_file(path, *, writable=False):
    """Pin the directory and file while reading, hashing or resuming a download."""
    flags = os.O_NOFOLLOW | os.O_NONBLOCK
    flags |= (os.O_RDWR | os.O_CREAT) if writable else os.O_RDONLY
    try:
        directory = os.open(path.parent, os.O_DIRECTORY | os.O_NOFOLLOW)
        try:
            fd = os.open(path.name, flags, 0o600, dir_fd=directory)
        finally:
            os.close(directory)
    except FileNotFoundError:
        raise
    except OSError as exc:
        raise ValueError(f"Unsafe file: {path.name}") from exc
    if not stat.S_ISREG(os.fstat(fd).st_mode):
        os.close(fd)
        raise ValueError(f"Unsafe file: {path.name}")
    with os.fdopen(fd, "r+b" if writable else "rb") as stream:
        def check():
            info = os.fstat(fd)
            if (not stat.S_ISREG(info.st_mode) or not os.path.samestat(info, path.lstat())
                    or (writable and info.st_nlink != 1)):
                raise ValueError(f"Unsafe file: {path.name}")
        check()
        yield stream
        check()


def remove_file(path):
    directory = os.open(path.parent, os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        try:
            info = os.stat(path.name, dir_fd=directory, follow_symlinks=False)
        except FileNotFoundError:
            return
        if not stat.S_ISREG(info.st_mode):
            raise ValueError(f"Unsafe file: {path.name}")
        os.unlink(path.name, dir_fd=directory)
    finally:
        os.close(directory)


def publish_file(part, dest):
    directory = os.open(dest.parent, os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        for path in (part, dest):
            try:
                info = os.stat(path.name, dir_fd=directory, follow_symlinks=False)
            except FileNotFoundError:
                if path == dest:
                    continue
                raise
            if not stat.S_ISREG(info.st_mode):
                raise ValueError(f"Unsafe file: {path.name}")
        os.replace(part.name, dest.name, src_dir_fd=directory, dst_dir_fd=directory)
    finally:
        os.close(directory)


def file_info(path):
    try:
        with regular_file(path) as stream:
            return os.fstat(stream.fileno()).st_size, stream.read(4) == b"GGUF"
    except FileNotFoundError:
        return None, False


def usable_bytes(path: Path, size: int | None) -> int:
    length, valid = file_info(path)
    return length if valid and (not size or length <= size) else 0


def shard_info(path, item):
    length, valid = file_info(path)
    return length, valid and (not item.get("size_bytes") or length == item["size_bytes"])


def valid_shard(path, item):
    return shard_info(path, item)[1]


def layouts(folder, mid, files):
    # llama.cpp derives sibling names from the primary. Never mix prefixes.
    for prefix in (mid + "__", ""):
        yield [folder / (prefix + Path(urlsplit(f["url"]).path).name) for f in files]


def shard_paths(folder, mid, files):
    check_folder(folder)
    prefixed, bare = layouts(folder, mid, files)
    if mid not in CATALOG_INFO or files != catalog_files(CATALOG_INFO[mid]):
        return prefixed

    def score(paths):
        valid = present = 0
        for path, item in zip(paths, files):
            try:
                valid += valid_shard(path, item)
            except ValueError:
                pass
            part = Path(f"{path}.part")
            present += (not path.is_symlink() and path.is_file()) or (not part.is_symlink() and part.is_file())
        return valid, present

    return max((prefixed, bare), key=score)


def catalog_files(entry):
    return entry.get("files") or [entry]


def primary_index(files):
    return next((i for i, item in enumerate(files) if item.get("role") == "primary"), 0)


def custom_group(path):
    match = SHARD.fullmatch(path.stem)
    if not match:
        return path.stem, 1, [path]
    stem, index, count = match.groups()
    if not 1 <= int(index) <= int(count):
        raise ValueError("Invalid shard index")
    return stem, int(index), [path.with_name(f"{stem}-{i:05d}-of-{count}{path.suffix}")
                              for i in range(1, int(count) + 1)]


def validate_model(path):
    check_folder(path.parent)
    if path.is_symlink() or path.suffix == ".part":
        raise ValueError("Unsafe model path")
    if not path.is_file():
        raise FileNotFoundError(f"Model not found: {path}")
    match = SHARD.fullmatch(path.stem)
    if match and int(match[2]) != 1:
        raise ValueError("Select the primary shard")
    for mid, entry in CATALOG_INFO.items():
        files = catalog_files(entry)
        for paths in layouts(path.parent, mid, files):
            if path in paths:
                if path != paths[primary_index(files)]:
                    raise ValueError("Select the primary shard")
                if not all(valid_shard(p, item) for p, item in zip(paths, files)):
                    raise ValueError("Incomplete or invalid catalog model")
                return
        if "files" in entry and (path.name.startswith(mid + "__") or path.stem == mid):
            raise ValueError("Unexpected catalog filename")
    if match and not all(valid_shard(p, {}) for p in custom_group(path)[2]):
        raise ValueError("Incomplete or invalid model shards")


def model_groups(folder):
    check_folder(folder)
    known = set()
    for mid, entry in CATALOG_INFO.items():
        files = catalog_files(entry)
        for paths in layouts(folder, mid, files):
            known.update(paths)
        yield mid, files, shard_paths(folder, mid, files)
    seen = set()
    for path in sorted(folder.iterdir()):
        base = path.with_name(path.name.removesuffix(".part"))
        if base in known or base.suffix not in (".gguf", ".gguf_file") or path.is_symlink():
            continue
        try:
            stem, _, paths = custom_group(base)
        except ValueError:
            continue
        mid = stem.split("__", 1)[0]
        if mid in CATALOG_INFO:
            # A custom URL may reuse a catalog ID. Keep its file separate.
            if "files" in CATALOG_INFO[mid] or stem == mid:
                continue
            mid = stem
        if paths[0] in seen or known.intersection(paths):
            continue
        seen.add(paths[0])
        yield mid, [{}] * len(paths), paths


def model_files(folder, deleting):
    check_folder(folder)
    if deleting in CATALOG_INFO:
        groups = layouts(folder, deleting, catalog_files(CATALOG_INFO[deleting]))
    else:
        groups = (paths for mid, _, paths in model_groups(folder) if mid == deleting)
    for paths in groups:
        for dest in paths:
            for path in (dest, Path(f"{dest}.part")):
                if path.is_symlink():
                    raise ValueError(f"Refusing symlink: {path.name}")
                if path.is_file():
                    yield path


def scan_models(folder: Path, active_path: str | None = None):
    models = {}
    for mid, files, paths in model_groups(folder):
        entry = CATALOG_INFO.get(mid, {})
        primary = paths[primary_index(files)]
        present = size = part_size = 0
        has_part = False
        complete = True
        for path, item in zip(paths, files):
            try:
                length, valid = shard_info(path, item)
            except ValueError:
                length, valid = None, False
            present += length is not None
            size += length or 0
            complete &= valid
            part = Path(f"{path}.part")
            try:
                info = part.lstat()
            except FileNotFoundError:
                continue
            if stat.S_ISREG(info.st_mode):
                has_part = True
                part_size += info.st_size
        partial = not complete and (present > 0 or has_part)
        active = any(str(p) == active_path for p in paths)
        if mid in models and (models[mid]["active"] or (models[mid]["complete"] and not active)):
            continue
        models[mid] = dict(
            id=mid, display_name=entry["label"] if "files" in entry else mid,
            url=entry.get("url"), catalog_url=entry.get("url"), quant=entry.get("quant"),
            offload_profile=entry.get("offload_profile") or (
                "qwen4_ssd_moe" if is_qwen4_offload_model(primary) else None),
            tags=entry.get("tags", []), shard_count=len(files), shards_present=present,
            complete=complete, installed=complete, active=active, size_bytes=size,
            path=str(primary) if primary.is_file() and not primary.is_symlink() else None,
            partial=partial, partial_bytes=size + part_size if partial else 0,
        )
    return list(models.values())


def remaining_bytes(folder, mid, files):
    remaining = 0
    for dest, item in zip(shard_paths(folder, mid, files), files):
        size = item["size_bytes"]
        partial = usable_bytes(Path(f"{dest}.part"), size)
        if usable_bytes(dest, size) != size:
            remaining += size - partial
    return remaining


def check_disk_space(folder: Path, remaining_bytes: int) -> None:
    check_folder(folder)
    margin = int(os.getenv("ASTRA_DOWNLOAD_MIN_FREE_BYTES") or 2**31)
    if margin < 0:
        raise ValueError("ASTRA_DOWNLOAD_MIN_FREE_BYTES must be nonnegative")
    free = shutil.disk_usage(folder).free
    if free < remaining_bytes + margin:
        raise ValueError(f"Not enough free storage: need {remaining_bytes + margin:,} bytes "
                         f"including {margin:,} bytes headroom, {free:,} bytes free")
