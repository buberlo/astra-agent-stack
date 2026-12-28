import hashlib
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
touch "$MODELS_DIR/curl-called"
if [[ "$3" == -fsI ]]; then
    printf 'HTTP/2 302\r\ncontent-length: 999\r\nHTTP/2 200\r\nContent-Length: %s\r\n' "$SIZE"
    exit 0
fi
[[ "$4" == --continue-at && "$5" == - ]]
printf '%s' "$BODY" >> "${!#}"
""")
    curl.chmod(0o755)

    def run(body, size=8, sha256=""):
        return subprocess.run(
            ["bash", str(SCRIPT), "download", "test", "https://example.com/m.gguf", sha256],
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


@pytest.mark.parametrize("digest", ["a" * 63, "g" * 64, "a" * 65])
def test_invalid_digest_before_download(tmp_path, download, digest):
    result = download("GGUFabcd", sha256=digest)
    assert result.returncode == 1
    assert "Invalid SHA-256" in result.stdout
    assert not (tmp_path / "curl-called").exists()


def test_existing_model_matches(tmp_path, download):
    dest = tmp_path / "test__m.gguf"
    dest.write_bytes(b"GGUFabcd")
    digest = hashlib.sha256(dest.read_bytes()).hexdigest().upper()
    result = download("unexpected", sha256=digest)
    assert result.returncode == 0
    assert "Already present" in result.stdout
    assert not (tmp_path / "curl-called").exists()


def test_existing_model_mismatch(tmp_path, download):
    dest = tmp_path / "test__m.gguf"
    dest.write_bytes(b"GGUFbad!")
    digest = hashlib.sha256(b"GGUFabcd").hexdigest()
    result = download("GGUFabcd", sha256=digest)
    assert result.returncode == 0
    assert "SHA-256 mismatch for existing file, re-downloading" in result.stdout.splitlines()
    assert dest.read_bytes() == b"GGUFabcd"


def test_verify_before_install(tmp_path, download):
    digest = hashlib.sha256(b"GGUFabcd").hexdigest()
    result = download("GGUFabcd", sha256=digest)
    assert result.returncode == 0, result.stdout + result.stderr
    assert "Verifying SHA-256..." in result.stdout
    assert result.stdout.index("SHA-256 OK") < result.stdout.index("ASTRA_MODEL_PATH")
    assert (tmp_path / "test__m.gguf").read_bytes() == b"GGUFabcd"


@pytest.mark.parametrize("recover", [False, True])
def test_mismatch_discards_partial(tmp_path, download, recover):
    partial = tmp_path / "test__m.gguf.part"
    if recover:
        partial.write_bytes(b"GGUFabcd")
    expected = "0" * 64
    actual = hashlib.sha256(b"GGUFabcd").hexdigest()
    result = download("GGUFabcd", sha256=expected)
    assert result.returncode == 4
    assert result.stdout.splitlines()[-1] == f"SHA-256 mismatch: expected {expected} got {actual}"
    assert "ASTRA_MODEL_PATH" not in result.stdout
    assert not (tmp_path / "test__m.gguf").exists()
    assert not partial.exists()
