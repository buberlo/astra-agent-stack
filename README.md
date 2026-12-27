# Astra Agent Stack (`NP05J` / `SM8750`)

On-device agentic AI runtime, background daemon, and Grok-Bot-style status & management app for the 1st-generation **RedMagic Astra Gaming Tablet** (Snapdragon 8 Elite / Hexagon v79 NPU, 12 GB RAM, Android 16 / RedMagicOS 11).

## Components
- `termux/` — Automated Termux installer & runner for `llama-server` (`llama.cpp` with `ggml-hexagon` `dspqueue` backend + Vulkan/CPU fallback), `tmux`, `termux-wake-lock`, and ADB Phantom-Process-Killer/Doze setup
- `daemon/` — Lightweight local control & agent orchestrator API (installs models/binaries, starts/stops `llama-server`, runs background agentic tool loops while screen is locked, streams status/logs/metrics)
- `app/` — Grok-Bot-style Android status, prompt & management app (one-tap install, service control, live telemetry, multi-turn agentic prompt/task UI, `ForegroundService` + `PARTIAL_WAKE_LOCK`)
- `docs/` — Architecture, RedMagicOS 11 lockscreen survival guide, and model benchmarks
- `scripts/` — Build, packaging, and ADB helper scripts
