# Astra Agent Stack (`NP05J` / `SM8750`)

On-device agentic AI runtime, background daemon, and Grok-Bot-style status & management app for the 1st-generation **RedMagic Astra Gaming Tablet** (Snapdragon 8 Elite / Hexagon v79 NPU, Adreno 830 GPU, 12 GB RAM, Android 16 / RedMagicOS 11).

## Quick start (tablet)

### 1. Host PC — lockscreen survival (optional but recommended)

With USB debugging enabled:

```bash
git clone https://github.com/buberlo/astra-agent-stack.git
cd astra-agent-stack
./scripts/adb-setup-np05j.sh
```

Install the Android APK from [Releases](https://github.com/buberlo/astra-agent-stack/releases) or CI artifacts (`app-debug.apk`).

### 2. Termux — bootstrap daemon + toolchain

In Termux:

```bash
pkg install git
git clone https://github.com/buberlo/astra-agent-stack.git ~/astra-agent-stack
cd ~/astra-agent-stack
bash termux/bootstrap.sh
```

This installs packages, creates `~/.astra-agent-stack`, and starts `python -m astra_daemon` in a `tmux` session with `termux-wake-lock`.

### 3. Build `llama-server` and download a model

```bash
cd ~/astra-agent-stack
bash termux/install-llama.sh
bash termux/download-model.sh download qwen3-4b-instruct-q4
```

### 4. Start inference

```bash
MODEL=$(ls ~/.astra-agent-stack/models/*qwen3-4b-instruct-q4*.gguf | head -1)
bash termux/run-llama-server.sh --model "$MODEL"
```

On SM8750, CPU inference defaults to `--device none --n-gpu-layers 0 --parallel 1 --threads 6 --threads-batch 6`. The stock Adreno 830 Vulkan driver aborts during inference. Zero GPU layers alone still lets llama-server attach Vulkan.

The daemon maps Vulkan requests from older configs and the Android app to CPU on SM8750. Set `ASTRA_FORCE_CPU=0` to honor Vulkan requests. For standalone launches, use `BACKEND` or `--backend`. Both launch paths accept `LLAMA_DEVICE`, `PARALLEL`, `THREADS`, `THREADS_BATCH` and `LLAMA_REASONING_BUDGET`. See the [device guide](docs/redmagic-os11-survival.md#inference-backends-on-sm8750) for configuration and reasoning controls.

### 5. Android app

Open **Astra Agent**, grant notifications, and use the dashboard to Start/Stop/Restart the server. The foreground service keeps supervision active while the screen is locked.

Daemon API: `http://127.0.0.1:8765/api/health` · `llama-server`: `http://127.0.0.1:8080`

## Repository layout

| Path | Description |
|------|-------------|
| `termux/` | Bootstrap, `llama-server` build/run, model downloads |
| `daemon/` | Python orchestrator + agent tool loop |
| `app/` | Kotlin / Jetpack Compose management APK |
| `scripts/` | ADB helpers for NP05J |
| `docs/` | Architecture and RedMagicOS survival guide |

See [docs/architecture.md](docs/architecture.md) and [docs/redmagic-os11-survival.md](docs/redmagic-os11-survival.md).

## Develop & CI

```bash
pip install -e './daemon[dev]' && python -m pytest -q daemon/tests
cd app && ./gradlew assembleDebug testDebugUnitTest
```

GitHub Actions runs pytest, shellcheck, and Gradle builds on every push/PR; version tags `v*` publish the debug APK to GitHub Releases.