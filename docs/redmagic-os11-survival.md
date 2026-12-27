# RedMagicOS 11 / Android 16 Lockscreen Survival (NP05J)

This guide keeps Termux (`tmux` + `termux-wake-lock`), `llama-server`, and the Astra daemon running while the Astra tablet screen is locked.

## One-shot ADB (host PC)

```bash
./scripts/adb-setup-np05j.sh
```

Windows:

```powershell
./scripts/adb-setup-np05j.ps1
```

The script:

1. Raises Android phantom process limits and disables phantom process monitoring (Android 16+).
2. Adds **Termux**, **Termux:API**, and **Astra Agent** (`com.buberlo.astraagent`) to the Doze whitelist.
3. Sets `RUN_IN_BACKGROUND` / `RUN_ANY_IN_BACKGROUND` app-ops to `allow`.
4. Grants Termux `RUN_COMMAND` (for future in-app bootstrap intents).

USB debugging must be enabled on the tablet.

## On-device (RedMagicOS 11)

1. **Battery** — Disable aggressive optimization / auto-clean for Termux, Termux:API, and Astra Agent Stack.
2. **Game Space / performance mode** — Allow background activity for Termux and the Astra app when gaming mode is active.
3. **Recent apps** — Pin/lock the Termux notification (tmux) and the Astra foreground service notification.
4. **Lock screen** — If your build offers “clear background apps on lock”, turn it off.

## Termux session layout

```bash
# Bootstrap (packages, dirs, daemon tmux)
bash termux/bootstrap.sh

# Build inference (Hexagon if SDK present, else Vulkan)
bash termux/install-llama.sh

# Download a curated model
bash termux/download-model.sh download qwen3-4b-instruct-q4

# Start llama-server in tmux
bash termux/run-llama-server.sh --model ~/.astra-agent-stack/models/qwen3-4b-instruct-q4__*.gguf --backend vulkan
```

Both `bootstrap.sh` and `run-llama-server.sh` call `termux-wake-lock` and use dedicated `tmux` sessions (`astra-daemon`, `astra-llama`).

## Inference backends on SM8750

| Backend | When to use | Notes |
|---------|-------------|--------|
| **Hexagon v79** | `HEXAGON_SDK_ROOT` set, DSP libs available | `ggml-hexagon` / dspqueue; best NPU path when SDK is on-device |
| **Vulkan** | Default on Termux without Hexagon SDK | Adreno 830 via `GGML_VULKAN`; reliable fallback |
| **CPU** | Debugging / thermal throttling | `GGML_NATIVE` Armv9 (`dotprod`, `i8mm`) |

The Android app labels the active backend on the dashboard; the daemon reports it via `/api/status`.