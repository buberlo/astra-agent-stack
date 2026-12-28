"""Network discovery and signed browser sessions for the daemon."""

import hmac
import ipaddress
import re
import secrets
import socket
import subprocess
from pathlib import Path

from aiohttp import web

from .config import DaemonConfig

TAILSCALE = ipaddress.ip_network("100.64.0.0/10")
COOKIE = "astra_session"


def ipv4_addresses() -> list[str]:
    candidates = []
    for command in (["ip", "-4", "-o", "addr", "show", "scope", "global"], ["ifconfig"]):
        try:
            output = subprocess.check_output(command, stderr=subprocess.DEVNULL, text=True, timeout=1)
            candidates.extend(re.findall(r"\binet\s+(?:addr:)?([\d.]+)", output))
        except (OSError, subprocess.SubprocessError):
            continue
        if candidates:
            break
    try:
        table = Path("/proc/net/fib_trie").read_text()
        candidates.extend(re.findall(r"\|-- ([\d.]+)\s+/32 host LOCAL", table))
    except OSError:
        pass
    # Ask the kernel for the default source address. No datagram is sent.
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
            sock.connect(("192.0.2.1", 9))
            candidates.append(sock.getsockname()[0])
    except OSError:
        pass
    addresses = []
    for value in dict.fromkeys(candidates):
        try:
            ip = ipaddress.IPv4Address(value)
        except ValueError:
            continue
        if not (ip.is_loopback or ip.is_unspecified or ip.is_multicast or ip.is_reserved):
            addresses.append(value)
    return addresses


def info(cfg: DaemonConfig) -> dict:
    lan, tailscale = [], []
    for address in ipv4_addresses():
        urls = tailscale if ipaddress.ip_address(address) in TAILSCALE else lan
        urls.append(f"http://{address}:{cfg.port}")
    return {
        "enabled": cfg.remote_access_enabled,
        "host": cfg.bind_host,
        "port": cfg.port,
        "urls": lan,
        "tailscale_urls": tailscale,
        "openai_base_urls": [url + "/v1" for url in lan + tailscale],
    }


def is_loopback(request: web.Request) -> bool:
    peer = request.transport.get_extra_info("peername") if request.transport else None
    addresses = [request.remote, peer[0] if peer else None]
    try:
        ips = [ipaddress.ip_address(value) for value in addresses if value]
    except ValueError:
        return False
    return bool(ips) and all((getattr(ip, "ipv4_mapped", None) or ip).is_loopback for ip in ips)


def local_host(host: str) -> bool:
    # Do not let an arbitrary DNS name inherit the loopback auth exemption.
    name = host.rsplit(":", 1)[0] if host.count(":") == 1 or "]:" in host else host
    if name.lower() == "localhost":
        return True
    try:
        ip = ipaddress.ip_address(name.strip("[]"))
        return (getattr(ip, "ipv4_mapped", None) or ip).is_loopback
    except ValueError:
        return False


def matches(value: object, secret: str) -> bool:
    return bool(secret) and isinstance(value, str) and hmac.compare_digest(value.encode(), secret.encode())


def sign(token: str, nonce: str) -> str:
    return hmac.digest(token.encode(), ("astra-session:" + nonce).encode(), "sha256").hex()


def session(token: str) -> str:
    nonce = secrets.token_hex(16)
    return nonce + "." + sign(token, nonce)


def valid_session(token: str, cookie: str) -> bool:
    nonce, _, signature = cookie.partition(".")
    return bool(token and nonce) and matches(signature, sign(token, nonce))
