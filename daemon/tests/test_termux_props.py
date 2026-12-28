from __future__ import annotations

import os
from pathlib import Path

import pytest

from astra_daemon.termux_props import (
    allow_external_apps_enabled,
    parse_allow_external_apps,
    termux_properties_path,
)


def test_missing_file_is_disabled(tmp_path: Path):
    assert allow_external_apps_enabled(tmp_path / "nope" / "termux.properties") is False


def test_directory_instead_of_file_is_disabled(tmp_path: Path):
    assert allow_external_apps_enabled(tmp_path) is False


def test_empty_file_is_disabled(tmp_path: Path):
    props = tmp_path / "termux.properties"
    props.write_text("", encoding="utf-8")
    assert allow_external_apps_enabled(props) is False


def test_plain_true(tmp_path: Path):
    props = tmp_path / "termux.properties"
    props.write_text("allow-external-apps=true\n", encoding="utf-8")
    assert allow_external_apps_enabled(props) is True


def test_commented_out_is_disabled():
    assert parse_allow_external_apps("# allow-external-apps=true\n") is False
    assert parse_allow_external_apps("   #allow-external-apps = true\n") is False


def test_whitespace_around_equals_and_case():
    assert parse_allow_external_apps("  allow-external-apps   =   TRUE  \n") is True
    assert parse_allow_external_apps("allow-external-apps=True") is True


def test_false_and_other_values():
    assert parse_allow_external_apps("allow-external-apps=false\n") is False
    assert parse_allow_external_apps("allow-external-apps=yes\n") is False
    assert parse_allow_external_apps("allow-external-apps\n") is False


def test_last_entry_wins():
    text = "allow-external-apps=true\nallow-external-apps = false\n"
    assert parse_allow_external_apps(text) is False
    text = "allow-external-apps=false\n# allow-external-apps=false\nallow-external-apps=true\n"
    assert parse_allow_external_apps(text) is True


def test_other_keys_and_similar_names_ignored():
    text = "allow-external-apps-extra=true\nextra-keys=true\nbell-character=vibrate\n"
    assert parse_allow_external_apps(text) is False


def test_crlf_and_blank_lines():
    assert parse_allow_external_apps("\r\n\r\nallow-external-apps = true\r\n") is True


def test_path_resolution(tmp_path: Path, monkeypatch: pytest.MonkeyPatch):
    monkeypatch.delenv("ASTRA_TERMUX_PROPERTIES", raising=False)
    monkeypatch.setenv("HOME", str(tmp_path))
    assert termux_properties_path() == tmp_path / ".termux" / "termux.properties"
    override = tmp_path / "custom.properties"
    monkeypatch.setenv("ASTRA_TERMUX_PROPERTIES", str(override))
    assert termux_properties_path() == override
    explicit = tmp_path / "explicit.properties"
    assert termux_properties_path(explicit) == explicit


def test_home_default_is_read(tmp_path: Path, monkeypatch: pytest.MonkeyPatch):
    monkeypatch.delenv("ASTRA_TERMUX_PROPERTIES", raising=False)
    monkeypatch.setenv("HOME", str(tmp_path))
    (tmp_path / ".termux").mkdir()
    (tmp_path / ".termux" / "termux.properties").write_text("allow-external-apps=true\n", encoding="utf-8")
    assert allow_external_apps_enabled() is True


async def test_status_reports_allow_external_apps(astra_client, tmp_path: Path, monkeypatch: pytest.MonkeyPatch):
    props = tmp_path / "termux.properties"
    monkeypatch.setenv("ASTRA_TERMUX_PROPERTIES", str(props))

    data = await (await astra_client.get("/api/status")).json()
    assert data["termux"] == {"allow_external_apps": False}

    props.write_text("# allow-external-apps=true\nallow-external-apps = false\n", encoding="utf-8")
    data = await (await astra_client.get("/api/status")).json()
    assert data["termux"]["allow_external_apps"] is False

    with props.open("a", encoding="utf-8") as fh:
        fh.write("allow-external-apps=true\n")
    data = await (await astra_client.get("/api/status")).json()
    assert data["termux"]["allow_external_apps"] is True
    assert "system" in data and "llama_server" in data
