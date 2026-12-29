#!/usr/bin/env bash
# Astra Agent Stack — one-shot Termux bootstrap for RedMagic Astra (NP05J).
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ASTRA_HOME="${ASTRA_HOME:-$HOME/.astra-agent-stack}"
ASTRA_REPO="${ASTRA_REPO:-$(cd "$SCRIPT_DIR/.." && pwd)}"
DAEMON_SESSION="astra-daemon"
LOG_DIR="$ASTRA_HOME/logs"
CONFIG_DIR="$ASTRA_HOME/config"
MODELS_DIR="$ASTRA_HOME/models"
STATE_DIR="$ASTRA_HOME/state"

progress() {
  # Structured line: ASTRA_PROGRESS|<phase>|<percent>|<message>
  local phase="${1:?}" percent="${2:?}" msg="${3:?}"
  printf 'ASTRA_PROGRESS|%s|%s|%s\n' "$phase" "$percent" "$msg"
}

progress "bootstrap" "0" "Starting Astra Agent Stack Termux bootstrap"

progress "bootstrap" "2" "Updating Termux package index"
pkg update -y

PACKAGES=(
  git cmake ninja clang python python-pip tmux curl jq termux-api
  pkg-config ripgrep
  openssl libandroid-spawn
)

progress "bootstrap" "5" "Installing packages: ${PACKAGES[*]}"
pkg install -y "${PACKAGES[@]}"
pkg install -y shaderc vulkan-headers vulkan-loader-android || progress bootstrap 10 "Vulkan unavailable, CPU build supported"

progress "bootstrap" "15" "Creating Astra directories under $ASTRA_HOME"
mkdir -p "$LOG_DIR" "$CONFIG_DIR" "$MODELS_DIR" "$STATE_DIR" "$ASTRA_HOME/bin" "$HOME/astra-workspace" "${ASTRA_WORKSPACE:-$HOME/astra-workspace}"

if [[ ! -f "$CONFIG_DIR/daemon.json" ]]; then
  cat >"$CONFIG_DIR/daemon.json" <<'EOF'
{
  "host": "127.0.0.1",
  "port": 8765,
  "bearer_token": "",
  "llama_server_url": "http://127.0.0.1:8080",
  "default_backend": "cpu",
  "default_ctx_size": 8192,
  "default_kv_cache_type": "q8_0",
  "ssd_offload_mode": "auto",
  "moe_cache_fit": true,
  "lazy_mode": true,
  "moe_cache_host_mib": null,
  "ple_path": null
}
EOF
  progress "bootstrap" "18" "Wrote default daemon config"
fi

export PATH="$ASTRA_HOME/bin:$PATH"

# Termux manages pip through pkg. Use the pure-Python aiohttp implementation.
progress bootstrap 22 "Installing daemon Python dependencies"
export AIOHTTP_NO_EXTENSIONS=1 YARL_NO_EXTENSIONS=1 MULTIDICT_NO_EXTENSIONS=1 FROZENLIST_NO_EXTENSIONS=1 PROPCACHE_NO_EXTENSIONS=1
python -m pip install -e "$ASTRA_REPO/daemon"

progress bootstrap 45 "Acquiring termux-wake-lock"
if termux-wake-lock; then
  touch "$STATE_DIR/wakelock.active"
else
  rm -f "$STATE_DIR/wakelock.active"
fi

if tmux has-session -t "$DAEMON_SESSION" 2>/dev/null; then
  progress "bootstrap" "90" "Daemon tmux session already running ($DAEMON_SESSION)"
else
  printf -v RUN_CMD 'export ASTRA_HOME=%q PYTHONPATH=%q; exec python -m astra_daemon >>%q 2>&1' \
    "$ASTRA_HOME" "$ASTRA_REPO/daemon" "$LOG_DIR/daemon.log"
  progress "bootstrap" "70" "Starting daemon in tmux session $DAEMON_SESSION"
  # Do not leak the job identity into the long-lived tmux server/daemon.
  env -u ASTRA_JOB_ID -u ASTRA_DAEMON_PID tmux new-session -d -s "$DAEMON_SESSION" bash -lc "$RUN_CMD"
  progress "bootstrap" "85" "Daemon started (logs: $LOG_DIR/daemon.log)"
fi

progress "bootstrap" "100" "Bootstrap complete. Daemon API: http://127.0.0.1:8765/api/health"
echo "ASTRA_BOOTSTRAP_OK|1"
