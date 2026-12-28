# Astra Agent Stack Architecture (v0.1)

Astra Agent Stack runs a local OpenAI-compatible inference server and agent orchestrator on the RedMagic Astra tablet (`NP05J`, Snapdragon 8 Elite / `SM8750`), supervised by a Grok-Bot-style Android management app.

## High-level flow

```mermaid
flowchart LR
  subgraph Android
    APK[Astra Agent APK]
    FGS[ForegroundService + WakeLock]
    APK --> FGS
  end
  subgraph Termux
    TMUX[tmux sessions]
    BOOT[bootstrap.sh]
    LLAMA[llama-server :8080]
    DAEMON[astra_daemon :8765]
    BOOT --> TMUX
    TMUX --> DAEMON
    TMUX --> LLAMA
  end
  FGS -->|HTTP localhost| DAEMON
  DAEMON -->|OpenAI /v1/chat/completions| LLAMA
  DAEMON -->|tools: shell, files, http, device| Termux
```

## Components

| Layer | Path | Role |
|-------|------|------|
| Termux bootstrap | `termux/bootstrap.sh` | Packages, `~/.astra-agent-stack` layout, wake-lock, daemon tmux session |
| Inference builder | `termux/install-llama.sh` | `llama-server` build: Hexagon v79 → Vulkan → CPU |
| Inference runner | `termux/run-llama-server.sh` | Jinja tool calling, KV cache reuse, metrics/slots |
| Models | `termux/download-model.sh` | Resumable HF GGUF downloads + curated catalog |
| Daemon | `daemon/astra_daemon` | HTTP + SSE API, jobs, SQLite tasks, agent tool loop |
| Android app | `app/` | Compose UI, foreground supervision, server controls |
| ADB survival | `scripts/adb-setup-np05j.*` | Phantom process killer, Doze whitelist |

## Daemon API (contract summary)

Base URL default: `http://127.0.0.1:8765` (optional `Authorization: Bearer <token>`).

| Method | Path | Description |
|--------|------|-------------|
| GET | `/api/health` | Liveness |
| GET | `/api/status` | Daemon, llama-server, RAM/thermal/battery |
| POST | `/api/server/start` | Start `llama-server` (`model`, `backend`, `ctx_size`, `kv_cache`) |
| POST | `/api/server/stop` | Stop server |
| POST | `/api/daemon/stop-all` | Stop llama-server, then shut the daemon down ("Stop all") |
| POST | `/api/server/restart` | Restart with body |
| GET | `/api/models` | Installed + catalog |
| POST | `/api/models/download` | Start download job (`id`, optional `url`) |
| DELETE | `/api/models/{id}` | Remove local GGUF |
| POST | `/api/setup/run` | Run bootstrap / install-llama (`kind`) |
| GET | `/api/jobs/{id}/stream` | SSE job output (`ASTRA_PROGRESS` lines) |
| GET | `/api/logs/stream` | SSE logs (`source=daemon|llama`) |
| POST | `/api/tasks` | Queue agentic task (`prompt`) |
| GET | `/api/tasks/{id}/stream` | SSE task events (deltas, tool calls, results) |

`llama-server` exposes OpenAI chat completions at `http://127.0.0.1:8080/v1/chat/completions` with `--jinja` for native tool calling.

If the model emits a tool call with malformed JSON arguments, arguments that are not a JSON object, or no function name, the daemon does not fail the task. It records a failed `tool_result` that explains the problem and lets the model retry within the normal tool iteration limit. The stored assistant tool call keeps valid JSON arguments so the conversation can be replayed to llama-server.

## Data directories

Under `~/.astra-agent-stack`:

- `models/` — GGUF files
- `config/daemon.json` — daemon bind URL/token and defaults
- `state/daemon.sqlite` — tasks, jobs, streamed events
- `logs/` — daemon and llama-server logs
- `bin/llama-server` — built inference binary