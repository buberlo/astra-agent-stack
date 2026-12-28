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
5. Disables the system-wide cached-apps freezer so RedMagicOS 11 on Android 16 can keep Termux running in the background.

Enable USB debugging before setup. Check the printed values for `cached_apps_freezer=disabled` and `activity_manager_native_boot.use_freezer=false`. Both helpers can be rerun.

To restore only the freezer settings, run `./scripts/adb-setup-np05j.sh --revert-freezer` or `./scripts/adb-setup-np05j.ps1 --revert-freezer` on Windows. This sets the global setting to `enabled` and deletes the native boot override (normally shown as `null`). The helpers print both values and exit before changing other settings.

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
bash termux/run-llama-server.sh --model ~/.astra-agent-stack/models/qwen3-4b-instruct-q4__*.gguf
```

Both `bootstrap.sh` and `run-llama-server.sh` call `termux-wake-lock` and use dedicated `tmux` sessions (`astra-daemon`, `astra-llama`).

## Inference backends on SM8750

| Backend | When to use | Notes |
|---------|-------------|--------|
| **CPU** | Default | `--device none --n-gpu-layers 0` prevents Vulkan attachment even on a Vulkan build. |
| **Hexagon v79** | Explicit request with a compatible build | Requires the Hexagon SDK and DSP libraries. |
| **Vulkan** | Experimental on a fixed driver | The stock Adreno 830 driver aborts in `mul_mat_vec_q4_k_f32_f32`. |

The daemon checks `getprop ro.soc.model` and maps Vulkan requests to CPU on SM8750, including requests from the Android app and older `daemon.json` files. The dashboard and `/api/status` show the selected backend. Set `force_cpu_on_sm8750` to `false` or export `ASTRA_FORCE_CPU=0` to allow Vulkan. Standalone launches use `BACKEND` or `--backend` directly.

Set daemon keys in `~/.astra-agent-stack/config/daemon.json` or export environment variables before starting the daemon. Environment variables take precedence. Restart the daemon and inference server after changing settings.

| Daemon key | Environment variable | Default | Effect |
|---|---|---|---|
| `llama_device` | `LLAMA_DEVICE` | `none` | CPU device selection. An empty string or `auto` omits `--device`. |
| `llama_parallel` | `PARALLEL` | 1 | Concurrent slots (`--parallel`) |
| `llama_threads` | `THREADS` | 6 | Generation threads (`--threads`) |
| `llama_threads_batch` | `THREADS_BATCH` | 6 | Prompt threads (`--threads-batch`) |
| `enable_thinking` | `ASTRA_ENABLE_THINKING` | false | Set to true or export `ASTRA_ENABLE_THINKING=1` for agent reasoning. |
| `default_max_tokens` | `ASTRA_DEFAULT_MAX_TOKENS` | 2048 | Per-completion cap. Use 0 or JSON `null` to omit the cap. |

Both launchers pass `--reasoning-budget 0` when supported. When the daemon starts the server with `enable_thinking` true, it omits that flag unless `LLAMA_REASONING_BUDGET` is set explicitly. For standalone launches, set `LLAMA_REASONING_BUDGET=off` to omit the flag or choose a positive token budget.

The agent's `device_status` tool summarizes temperatures, battery, memory, load and server status. Pass `{"verbose": true}` for raw zones and memory counters. The HTTP status endpoint always includes the full system data.
