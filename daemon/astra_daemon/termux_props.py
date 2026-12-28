from __future__ import annotations

import os
from pathlib import Path

ALLOW_EXTERNAL_APPS = "allow-external-apps"


def termux_properties_path(path: str | os.PathLike[str] | None = None) -> Path:
    """Resolve ~/.termux/termux.properties.

    An explicit ``path`` wins, then ``ASTRA_TERMUX_PROPERTIES`` (tests), then
    ``$HOME`` and finally the passwd home of the current user.
    """
    if path is not None:
        return Path(path).expanduser()
    override = os.environ.get("ASTRA_TERMUX_PROPERTIES", "").strip()
    if override:
        return Path(override).expanduser()
    home = os.environ.get("HOME", "").strip()
    base = Path(home) if home else Path.home()
    return base / ".termux" / "termux.properties"


def parse_allow_external_apps(text: str) -> bool:
    """Return True iff the last ``allow-external-apps`` entry equals ``true``.

    Mirrors Java ``.properties`` / Termux semantics: blank lines and lines whose
    first non-whitespace character is ``#`` are ignored, keys and values are
    split on the first ``=`` and stripped, and a later entry overrides an
    earlier one. Comparison of the value is case-insensitive.
    """
    value: str | None = None
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        if "=" not in line:
            continue
        key, _, val = line.partition("=")
        if key.strip() == ALLOW_EXTERNAL_APPS:
            value = val.strip()
    return value is not None and value.lower() == "true"


def allow_external_apps_enabled(path: str | os.PathLike[str] | None = None) -> bool:
    """Read termux.properties and report whether RUN_COMMAND is allowed."""
    target = termux_properties_path(path)
    try:
        text = target.read_text(encoding="utf-8", errors="replace")
    except (OSError, ValueError):
        return False
    return parse_allow_external_apps(text)
