"""Validate Android proposals. Only the client can execute an action."""

import ipaddress
import re
import unicodedata
import uuid
from datetime import datetime
from urllib.parse import urlsplit

FIELDS = {
    "copy_clipboard": {"text"},
    "set_alarm": {"hour", "minute", "message"},
    "create_calendar_event": {"title", "description", "start_iso", "end_iso"},
    "open_url": {"url"},
    "share_text": {"subject", "text"},
}


def validate_url(url):
    if (re.search(r"[\s\x00-\x1f\x7f-\x9f\\<>\x22{}|^\x60]", url)
            or any(unicodedata.category(char) == "Cf" for char in url)
            or re.search(r"%(?![a-fA-F0-9]{2})", url)):
        raise ValueError("Invalid URL characters")
    parts = urlsplit(url)
    host = parts.hostname
    if (parts.scheme not in ("http", "https") or not host or parts.username is not None
            or parts.netloc.endswith(":") or parts.port == 0):
        raise ValueError("Expected an HTTP or HTTPS URL with a valid host")
    if ":" in host:
        ipaddress.IPv6Address(host)
        if "%" in host or not re.fullmatch(r"\[[\da-fA-F:.]+\](?::[0-9]+)?", parts.netloc):
            raise ValueError("Invalid IPv6 authority")
    elif not re.fullmatch(r"[a-zA-Z0-9.-]+(?::[0-9]+)?", parts.netloc):
        raise ValueError("Invalid URL authority")
    elif re.fullmatch(r"[0-9.]+", host):
        ipaddress.IPv4Address(host)
    elif len(host) > 253 or not all(
        re.fullmatch(r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?", label)
        for label in host.split(".")
    ):
        raise ValueError("Invalid URL host")


def parse_time(value):
    match = re.fullmatch(
        r"[0-9]{4}-\d\d-\d\dT\d\d:\d\d(?::\d\d(?:\.(\d{1,9}))?)?"
        r"(?:Z|[+-](?:(?:0\d|1[0-7]):[0-5]\d|18:00))?", value, re.ASCII,
    )
    if not match:
        raise ValueError("Expected an ISO-8601 datetime")
    # datetime keeps microseconds. Retain the remaining digits when comparing instants.
    nanos = (match[1] or "").ljust(9, "0")[6:]
    return datetime.fromisoformat(value), nanos


def propose(action, params):
    if not isinstance(action, str) or action not in FIELDS:
        raise ValueError("Unknown device action")
    if not isinstance(params, dict) or params.keys() - FIELDS[action]:
        raise ValueError("Expected an object with only allowed action parameters")

    def text(key, maximum, optional=False):
        value = params.get(key, "" if optional else None)
        if not isinstance(value, str) or len(value) > maximum or (not optional and not value.strip()):
            raise ValueError(f"{key} must be {'optional' if optional else 'non-empty'} text up to {maximum} characters")
        return value

    if action == "set_alarm":
        hour, minute = params.get("hour"), params.get("minute")
        if type(hour) is not int or not 0 <= hour <= 23 or type(minute) is not int or not 0 <= minute <= 59:
            raise ValueError("Expected integer hour (0-23) and minute (0-59)")
        message = text("message", 200, True)
        summary = f"Set alarm {hour:02}:{minute:02}" + (f" · {message}" if message else "")
    elif action == "create_calendar_event":
        title = text("title", 200)
        text("description", 2000, True)
        start = parse_time(text("start_iso", 64))
        if "end_iso" in params:
            end = parse_time(text("end_iso", 64))
            if bool(start[0].tzinfo) != bool(end[0].tzinfo) or end < start:
                raise ValueError("end_iso must use compatible timezone information and be at or after start_iso")
        summary = f"Add calendar event · {title} · {params['start_iso']}"
    elif action == "open_url":
        url = text("url", 10000)
        validate_url(url)
        summary = f"Open {url}"
    elif action == "share_text":
        text("subject", 200, True)
        text("text", 10000)
        summary = "Share text"
    else:
        text("text", 10000)
        summary = "Copy to clipboard"
    return {"action_id": uuid.uuid4().hex, "action": action, "summary": summary}
