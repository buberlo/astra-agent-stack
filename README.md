# Astra Agent Stack (`NP05J` / `SM8750`)

On-device agentic AI runtime, background daemon, and Grok-Bot-style status & management app for the 1st-generation **RedMagic Astra Gaming Tablet** (Snapdragon 8 Elite / Hexagon v79 NPU, Adreno 830 GPU, 12 GB RAM, Android 16 / RedMagicOS 11).

## Chat canvas (v2.6.0)

In landscape windows at least 840 dp wide, the first successful file write or edit opens a canvas beside chat. Use the split icon to collapse or reopen it, or to open it full screen in portrait and smaller windows. Pick a file to see its current workspace contents, reload it, copy source, or open it in Files.

Preview supports self-contained HTML, SVG, simple Markdown, PNG, JPEG and WebP up to 512 KiB. Only HTML runs JavaScript. External resources are blocked. Tapped web links open through the Android app chooser. Diff compares distinct text versions from the active chat. The daemon keeps the two latest distinct tool writes in memory for up to four recent chat and file pairs, so rapid edits can be compared even with Canvas closed. Otherwise Canvas uses its own recent snapshots.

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
bash termux/download-model.sh download qwen3-4b-instruct-q4 "" \
  3605803b982cb64aead44f6c1b2ae36e3acdb41d8e46c8a94c6533bc4c67e597
```

The empty URL selects the built-in catalog URL. The final argument supplies the expected SHA-256.
The app and daemon use catalog hashes automatically when available. Gemma 3 has no pinned hash or size,
so it uses the GGUF header and the server's advertised size when available.

### 4. Start inference

```bash
MODEL=$(ls ~/.astra-agent-stack/models/*qwen3-4b-instruct-q4*.gguf | head -1)
bash termux/run-llama-server.sh --model "$MODEL"
```

On SM8750, CPU inference defaults to `--device none --n-gpu-layers 0 --parallel 1 --threads 6 --threads-batch 6`. The stock Adreno 830 Vulkan driver aborts during inference. Zero GPU layers alone still lets llama-server attach Vulkan.

The daemon maps Vulkan requests from older configs and the Android app to CPU on SM8750. Set `ASTRA_FORCE_CPU=0` to honor Vulkan requests. For standalone launches, use `BACKEND` or `--backend`. Both launch paths accept `LLAMA_DEVICE`, `PARALLEL`, `THREADS`, `THREADS_BATCH` and `LLAMA_REASONING_BUDGET`. See the [device guide](docs/redmagic-os11-survival.md#inference-backends-on-sm8750) for configuration and reasoning controls.

### 5. Android app

Open **Astra Agent**, grant notifications, and use the dashboard to Start/Stop/Restart the server. The foreground service keeps supervision active while the screen is locked.

Optional [offline reply speech](docs/offline-tts.md) reads live replies in German or US English. Enable it in **Settings → Voice & Speech**.
Optional [hands-free voice](docs/hands-free-voice.md) sends speech automatically in foreground chats and lets you interrupt spoken replies.

Daemon API: `http://127.0.0.1:8765/api/health` · `llama-server`: `http://127.0.0.1:8080`

## Remote web access

Remote access starts disabled. If you already run an older build of 1.7.2, use **Logs & Settings → Advanced → Reinstall daemon** once to install the bundled sources. Automatic sync skips matching versions.

1. In **Logs & Settings → Remote Web Access**, turn on **Remote Web UI & LAN Server**.
2. Open one of the LAN or Tailscale URLs in a browser and sign in with the Access Token. The browser loads all assets from the device. Chat, status, workspace downloads and logs work without internet access. Downloading new models requires access to the catalog hosts.
3. For an OpenAI-compatible client, append `/v1` to the URL and use the token as the API key. Start llama-server in **Status** before calling `GET /v1/models` or `POST /v1/chat/completions`. Both JSON and streaming chat are supported.

**Use a trusted network.** Enabling access binds all IPv4 interfaces, including LAN even when using Tailscale. HTTP is unencrypted. Anyone with the token can operate the daemon, access workspace files and change remote settings. **Rotate** revokes existing browser sessions. A separately configured legacy bearer token remains valid. Turning the switch off restores the configured host, which defaults to `127.0.0.1`.

The daemon stores `remote_access_enabled` and `remote_token` in `$ASTRA_HOME/config/daemon.json`. The default home is `~/.astra-agent-stack`. Startup overrides `ASTRA_REMOTE_ACCESS` and `ASTRA_REMOTE_TOKEN` take precedence on each launch. Remove or update overrides when changing settings through the app.

## Build and install Android apps on the tablet

With the daemon and a local model running, you can build Java apps entirely on the tablet. No computer or ADB connection is required.

1. Open **Setup → Stack controls → Install Android SDK**. Keep at least 350 MB free and allow the Termux package installation and Android 35 download to finish. Reinstalling refreshes the platform library and keeps the existing signing key.
2. In **Agent**, try “Create a Java Android app in `hello` with a launcher activity that shows Hello, Astra. Target Android 35. Use `build_android_apk` to compile and sign it.”
3. In **Built Android APKs** on Agent or Setup, check the project path and tap **Install**. If Android asks, allow **Install unknown apps** for Astra Agent, return and tap **Install** again. Confirm the installation in Android.

The tool expects `AndroidManifest.xml` with a package name, Java files under `src/`, and optional resources under `res/`. The example produces `~/astra-workspace/hello/dist/hello-debug.apk`. This workflow uses the SDK tools directly and does not resolve Gradle dependencies. Keep `~/astra-debug.jks` to update the same app later. Use this local debug key only for development.

## APK signing and updates

CI signs the debug and release APKs with a stable key, so `adb install -r` updates the app in place across versions. Check a downloaded APK with `apksigner verify --print-certs app-debug.apk`; the signer certificate SHA-256 must be:

```
6A:CA:79:60:49:D2:6E:7A:F8:92:C8:61:55:9A:12:DC:7C:1B:1E:40:71:B0:77:1B:A6:7D:A9:5C:BC:F4:E3:5B
```

**One-time step:** the v1.0 and v1.1 releases were signed with ephemeral CI debug keys. Uninstall the app once (`adb uninstall com.buberlo.astraagent`) before installing the first stably signed build. After that, `adb install -r` works for every update. See [docs/apk-signing.md](docs/apk-signing.md).

## Repository layout

| Path | Description |
|------|-------------|
| `termux/` | Bootstrap, `llama-server` build/run, model downloads |
| `daemon/` | Python orchestrator + agent tool loop |
| `app/` | Kotlin / Jetpack Compose management APK |
| `scripts/` | ADB helpers for NP05J |
| `docs/` | Architecture and RedMagicOS survival guide |

See [docs/architecture.md](docs/architecture.md), [docs/redmagic-os11-survival.md](docs/redmagic-os11-survival.md) and [docs/apk-signing.md](docs/apk-signing.md).

## Develop & CI

```bash
pip install -e './daemon[dev]' && python -m pytest -q daemon/tests
cd app && ./gradlew assembleDebug testDebugUnitTest
```

GitHub Actions runs pytest, shellcheck, and Gradle builds on every push/PR; version tags `v*` publish the debug APK to GitHub Releases. CI builds are signed with the stable signing key (see [APK signing and updates](#apk-signing-and-updates)).

## In-app updates

The **Logs & Settings** tab has an **App update** card. It checks the latest GitHub release (`https://api.github.com/repos/buberlo/astra-agent-stack/releases/latest`), compares its tag (`vX.Y.Z`) with the installed `versionName`, and shows both versions plus a snippet of the release notes. When a newer release exists, **Download & install** downloads the release APK (`app-debug.apk`) into the app cache with a bytes/percent progress bar.

Before the installer opens, the app checks that the downloaded file is an APK for `com.buberlo.astraagent` and that it is signed with the Astra stable signing key (SHA-256 `6A:CA:79:…:E3:5B`). It then opens the Android package installer through the existing `FileProvider`. If "Install unknown apps" is not allowed for Astra Agent, the card asks you to allow it in Settings and offers **Install update** to continue. Network errors, GitHub rate limits and missing releases are shown in the card instead of crashing the app.

In-place updates only work between builds signed with the same key. Builds installed from the v1.0 or v1.1 releases must be uninstalled once first (see [APK signing and updates](#apk-signing-and-updates)).
