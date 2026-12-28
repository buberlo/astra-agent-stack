import os
import subprocess
from pathlib import Path

import pytest

SCRIPT = Path(__file__).resolve().parents[2] / "termux" / "download-model.sh"


@pytest.fixture
def download(tmp_path):
    curl = tmp_path / "curl"
    curl.write_text(r"""#!/usr/bin/env bash
set -eu
if [[ "$3" == -fsI ]]; then
    printf 'HTTP/2 302\r\ncontent-length: 999\r\nHTTP/2 200\r\nContent-Length: %s\r\n' "$SIZE"
    exit 0
fi
[[ "$4" == --continue-at && "$5" == - ]]
printf '%s' "$BODY" >> "${!#}"
""")
    curl.chmod(0o755)

    def run(body, size=8):
        return subprocess.run(
            ["bash", str(SCRIPT), "download", "test", "https://example.com/m.gguf"],
            env=dict(os.environ, PATH=f"{tmp_path}:{os.environ['PATH']}", MODELS_DIR=str(tmp_path),
                     BODY=body, SIZE=str(size)),
            capture_output=True, text=True, timeout=10,
        )

    return run


def test_short_download_stays_resumable(tmp_path, download):
    dest = tmp_path / "test__m.gguf"
    partial = tmp_path / "test__m.gguf.part"
    result = download("GGUFab")
    assert result.returncode != 0
    assert "expected 8 bytes, received 6" in result.stdout
    assert "ASTRA_MODEL_PATH" not in result.stdout
    assert not dest.exists()
    assert partial.read_bytes() == b"GGUFab"

    result = download("cd")
    assert result.returncode == 0, result.stdout + result.stderr
    assert dest.read_bytes() == b"GGUFabcd"
    assert not partial.exists()


@pytest.mark.parametrize("stale", [b"<html>", b"GGUFtoo-long"])
def test_retry_replaces_unusable_partial(tmp_path, download, stale):
    (tmp_path / "test__m.gguf.part").write_bytes(stale)
    result = download("GGUFabcd")
    assert result.returncode == 0, result.stdout + result.stderr
    assert (tmp_path / "test__m.gguf").read_bytes() == b"GGUFabcd"


def test_finished_partial_needs_no_more_bytes(tmp_path, download):
    (tmp_path / "test__m.gguf.part").write_bytes(b"GGUFabcd")
    result = download("unexpected")
    assert result.returncode == 0, result.stdout + result.stderr
    assert (tmp_path / "test__m.gguf").read_bytes() == b"GGUFabcd"


def test_unknown_size_allows_resume(tmp_path, download):
    (tmp_path / "test__m.gguf.part").write_bytes(b"GGUFab")
    result = download("cd", size="")
    assert result.returncode == 0, result.stdout + result.stderr
    assert (tmp_path / "test__m.gguf").read_bytes() == b"GGUFabcd"
