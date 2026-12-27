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
  git cmake ninja clang python tmux curl jq termux-api
  vulkan-headers vulkan-loader-android
  openssl libandroid-spawn
)

progress "bootstrap" "5" "Installing packages: ${PACKAGES[*]}"
pkg install -y "${PACKAGES[@]}"

progress "bootstrap" "15" "Creating Astra directories under $ASTRA_HOME"
mkdir -p "$LOG_DIR" "$CONFIG_DIR" "$MODELS_DIR" "$STATE_DIR" "$ASTRA_HOME/bin"

if [[ ! -f "$CONFIG_DIR/daemon.json" ]]; then
  cat >"$CONFIG_DIR/daemon.json" <<'EOF'
{
  "host": "127.0.0.1",
  "port": 8765,
  "bearer_token": "",
  "llama_server_url": "http://127.0.0.1:8080",
  "models_dir": "~/.astra-agent-stack/models",
  "default_backend": "vulkan",
  "default_ctx_size": 8192,
  "default_kv_cache_type": "q8_0"
}
EOF
  progress "bootstrap" "18" "Wrote default daemon config"
fi

export PATH="$ASTRA_HOME/bin:$PATH"

# Install Python deps for daemon (wheels only, no native compile).
progress "bootstrap" "22" "Installing daemon Python dependencies"
pip install --upgrade pip wheel
pip install 'aiohttp>=3.9' 'pytest>=8.0' 'pytest-asyncio>=0.23'

if [[ -d "$ASTRA_REPO/daemon" ]]; then
  progress "bootstrap" "35" "Daemon source found at $ASTRA_REPO/daemon"
else
  progress "bootstrap" "30" "Clone or copy astra-agent-stack into $ASTRA_REPO (optional for pip -e install)"
fi

if [[ -f "$ASTRA_REPO/daemon/pyproject.toml" ]] || [[ -f "$ASTRA_REPO/daemon/setup.cfg" ]]; then
  pip install -e "$ASTRA_REPO/daemon" || pip install "$ASTRA_REPO/daemon"
elif [[ -d "$ASTRA_REPO/daemon/astra_daemon" ]]; then
  export PYTHONPATH="$ASTRA_REPO/daemon:${PYTHONPATH:-}"
fi

progress "bootstrap" "45" "Acquiring termux-wake-lock"
termux-wake-lock || true

if tmux has-session -t "$DAEMON_SESSION" 2>/dev/null; then
  progress "bootstrap" "90" "Daemon tmux session already running ($DAEMON_SESSION)"
else
  DAEMON_ENTRY="$ASTRA_REPO/daemon/astra_daemon/__main__.py"
  if [[ ! -f "$DAEMON_ENTRY" ]]; then
  DAEMON_ENTRY="$(python -c "import astra_daemon; import os; print(os.path.join(os.path.dirname(astra_daemon.__file__), '__main__.py'))" 2>/dev/null || true)"
  fi
  RUN_CMD="cd '${ASTRA_REPO:-$HOME}/daemon' 2>/dev/null || cd '$ASTRA_HOME'; export ASTRA_HOME='$ASTRA_HOME'; export PYTHONPATH='${ASTRA_REPO}/daemon:${PYTHONPATH:-}'; termux-wake-lock; python -m astra_daemon 2>&1 | tee -a '$LOG_DIR/daemon.log'"
  progress "bootstrap" "70" "Starting daemon in tmux session $DAEMON_SESSION"
  tmux new-session -d -s "$DAEMON_SESSION" bash -lc "$RUN_CMD"
  progress "bootstrap" "85" "Daemon started (logs: $LOG_DIR/daemon.log)"
fi

progress "bootstrap" "100" "Bootstrap complete. Daemon API: http://127.0.0.1:8765/api/health"
echo "ASTRA_BOOTSTRAP_OK|1"