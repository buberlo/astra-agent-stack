#!/usr/bin/env bash
# Astra Agent Stack — install daemon/Termux sources shipped by the Astra APK.
#
# Usage: sync-daemon-sources.sh TARBALL [EXPECTED_VERSION]
#
# The APK sends this script and the runtime-sources tarball (same file list as
# scripts/provision-astra-adb.sh) to Termux through RUN_COMMAND stdin, then runs
# this script. It stages and verifies the tarball, backs up the current
# ~/.astra-agent-stack/repo (keeping the last 2 backups), replaces the repo
# contents in place, restarts only the daemon tmux session (the daemon is killed
# with SIGKILL: current daemons leave llama-server running on graceful shutdown,
# but an older installed daemon or a rollback target may still stop it from its
# cleanup hook, so SIGKILL keeps llama-server alive in every case), and
# re-checks /api/health. If the new daemon does not become healthy, the backup
# is restored and the previous daemon restarted.
#
# Output lines (parsed by the app / humans):
#   ASTRA_SYNC|<percent>|<message>
#   ASTRA_SYNC_OK|<daemon version>
#   ASTRA_SYNC_FAIL|<reason>
set -uo pipefail

ASTRA_HOME="${ASTRA_HOME:-$HOME/.astra-agent-stack}"
REPO="$ASTRA_HOME/repo"
BACKUP_ROOT="$ASTRA_HOME/repo-backups"
LOG_DIR="$ASTRA_HOME/logs"
STATE_DIR="$ASTRA_HOME/state"
CONFIG="$ASTRA_HOME/config/daemon.json"
DAEMON_SESSION="=astra-daemon"
KEEP_BACKUPS=2

tarball="${1:-}"
expected="${2:-}"

mkdir -p "$LOG_DIR" "$STATE_DIR" 2>/dev/null || true
if [ -d "$LOG_DIR" ]; then
  exec > >(tee -a "$LOG_DIR/daemon-sync.log") 2>&1
fi
echo "== daemon sync $(date '+%Y-%m-%d %H:%M:%S')"

progress() { printf 'ASTRA_SYNC|%s|%s\n' "$1" "$2"; }

staging=""
lock="$STATE_DIR/daemon-sync.lock"
locked=0
cleanup() {
  [ -n "$staging" ] && rm -rf "$staging"
  [ "$locked" = 1 ] && rm -rf "$lock"
}
trap cleanup EXIT

fail() {
  printf 'ASTRA_SYNC_FAIL|%s\n' "$1"
  exit 1
}

# Serialize concurrent syncs (e.g. auto-sync racing the button after an app restart).
if ! mkdir "$lock" 2>/dev/null; then
  if [ -n "$(find "$lock" -maxdepth 0 -mmin +10 2>/dev/null)" ]; then
    rm -rf "$lock"
  fi
  mkdir "$lock" 2>/dev/null || fail "another daemon sync is running"
fi
locked=1

PYTHON="$(command -v python || command -v python3 || true)"

daemon_version_of() {
  # Reads __version__ = "x.y.z" from a daemon package directory.
  sed -nE 's/^__version__[[:space:]]*=[[:space:]]*"([^"]+)".*/\1/p' "$1/astra_daemon/__init__.py" 2>/dev/null | head -n 1
}

llama_pids() {
  ps -A -o pid,args 2>/dev/null | awk '$2 ~ /(^|\/)llama-server$/ { printf "%s ", $1 }'
}

# Health endpoint from config (port, bearer token), overridable for tests.
health_url="${ASTRA_HEALTH_URL:-}"
bearer=""
if [ -z "$health_url" ]; then
  port=8765
  if [ -f "$CONFIG" ] && [ -n "$PYTHON" ]; then
    cfg="$("$PYTHON" - "$CONFIG" <<'PY' 2>/dev/null
import json, sys
d = json.load(open(sys.argv[1]))
print(int(d.get("port", 8765)))
print(d.get("bearer_token") or "")
PY
)"
    port="$(printf '%s\n' "$cfg" | sed -n 1p)"
    bearer="$(printf '%s\n' "$cfg" | sed -n 2p)"
    [[ "$port" =~ ^[0-9]+$ ]] || port=8765
  fi
  health_url="http://127.0.0.1:${port}/api/health"
fi

health_version() {
  local args=(-fsS --max-time 2)
  [ -n "$bearer" ] && args+=(-H "Authorization: Bearer $bearer")
  curl "${args[@]}" "$health_url" 2>/dev/null |
    sed -nE 's/.*"version"[[:space:]]*:[[:space:]]*"([^"]+)".*/\1/p' | head -n 1
}

start_daemon() {
  local run_cmd
  (termux-wake-lock && touch "$STATE_DIR/wakelock.active") >/dev/null 2>&1 || true
  printf -v run_cmd 'export ASTRA_HOME=%q PYTHONPATH=%q; exec %q -m astra_daemon >>%q 2>&1' \
    "$ASTRA_HOME" "$REPO/daemon" "$PYTHON" "$LOG_DIR/daemon.log"
  env -u ASTRA_JOB_ID -u ASTRA_DAEMON_PID tmux new-session -d -s astra-daemon -c "$REPO/daemon" bash -lc "$run_cmd"
}

stop_daemon() {
  if tmux has-session -t "$DAEMON_SESSION" 2>/dev/null; then
    # SIGKILL rather than SIGTERM: daemons before the shutdown decoupling stop
    # llama-server from their aiohttp cleanup hook, and a rollback can restore
    # such a daemon. SIGKILL skips that hook for old and new daemons alike.
    for pane_pid in $(tmux list-panes -t "$DAEMON_SESSION" -F '#{pane_pid}' 2>/dev/null); do
      # Also kill python children of a pane shell before the shell itself.
      for child in $(ps -A -o pid,ppid,args 2>/dev/null | awk -v p="$pane_pid" '$2 == p && $3 ~ /(^|\/)python[0-9.]*$/ && / -m astra_daemon( |$)/ { print $1 }'); do
        kill -KILL "$child" 2>/dev/null || true
      done
      kill -KILL "$pane_pid" 2>/dev/null || true
    done
    tmux kill-session -t "$DAEMON_SESSION" 2>/dev/null || true
  fi
  # Catch daemon processes that survived outside the tmux pane.
  for pid in $(ps -A -o pid,args 2>/dev/null | awk '$2 ~ /(^|\/)python[0-9.]*$/ && / -m astra_daemon( |$)/ { print $1 }'); do
    kill -KILL "$pid" 2>/dev/null || true
  done
  sleep 1
}

wait_healthy() {
  local v=""
  for _ in $(seq 1 45); do
    v="$(health_version)"
    [ -n "$v" ] && break
    sleep 1
  done
  printf '%s' "$v"
}

replace_repo_contents() {
  # Replace contents in place so an editable pip install keeps pointing at $REPO.
  mkdir -p "$REPO" || return 1
  find "$REPO" -mindepth 1 -maxdepth 1 -exec rm -rf {} + || return 1
  cp -a "$1/." "$REPO/" || return 1
  chmod +x "$REPO"/termux/*.sh 2>/dev/null || true
}

backup=""
rollback() {
  progress 90 "Rolling back to previous sources"
  if [ -n "$backup" ] && [ -d "$backup" ]; then
    replace_repo_contents "$backup" || true
  fi
  stop_daemon
  start_daemon || true
  fail "$1 (rolled back)"
}

[ -n "$tarball" ] || fail "missing tarball argument"
[ -f "$tarball" ] || fail "tarball not found: $tarball"
command -v tar >/dev/null 2>&1 || fail "tar is not installed in Termux"
[ -n "$PYTHON" ] || fail "python is not installed in Termux"
command -v tmux >/dev/null 2>&1 || fail "tmux is not installed in Termux"

progress 10 "Staging bundled sources"
staging="$(mktemp -d "${TMPDIR:-/tmp}/astra-sync.XXXXXX")" || fail "cannot create staging directory"
mkdir -p "$staging/new"
tar -xzf "$tarball" -C "$staging/new" || fail "cannot extract tarball"
[ -f "$staging/new/daemon/astra_daemon/__main__.py" ] || fail "tarball has no daemon sources"
[ -f "$staging/new/termux/bootstrap.sh" ] || fail "tarball has no Termux scripts"
new_version="$(daemon_version_of "$staging/new/daemon")"
[ -n "$new_version" ] || fail "cannot read version of bundled daemon"
if [ -n "$expected" ] && [ "$new_version" != "$expected" ]; then
  fail "bundled daemon version $new_version does not match app version $expected"
fi
if ! "$PYTHON" -m py_compile "$staging/new"/daemon/astra_daemon/*.py >/dev/null 2>&1; then
  fail "bundled daemon sources do not compile"
fi
find "$staging/new/daemon" -name __pycache__ -type d -prune -exec rm -rf {} + 2>/dev/null || true

old_version=""
if [ -f "$REPO/daemon/astra_daemon/__init__.py" ]; then
  old_version="$(daemon_version_of "$REPO/daemon")"
fi
progress 25 "Bundled daemon $new_version (installed: ${old_version:-none})"

mkdir -p "$BACKUP_ROOT"
if [ -d "$REPO" ]; then
  backup="$BACKUP_ROOT/repo-$(date +%Y%m%d-%H%M%S)-$$"
  progress 35 "Backing up current sources"
  cp -a "$REPO" "$backup" || fail "backup failed"
fi

progress 50 "Installing daemon $new_version into $REPO"
replace_repo_contents "$staging/new" || rollback "cannot install new sources into $REPO"

llama_before="$(llama_pids)"

progress 65 "Restarting daemon tmux session"
stop_daemon
start_daemon || rollback "cannot start daemon tmux session"

progress 80 "Waiting for daemon health"
running="$(wait_healthy)"
if [ -z "$running" ]; then
  tail -n 20 "$LOG_DIR/daemon.log" 2>/dev/null || true
  rollback "daemon did not become healthy after restart"
fi
if [ "$running" != "$new_version" ]; then
  rollback "daemon reports $running after installing $new_version"
fi

# Keep only the newest $KEEP_BACKUPS backups (names sort chronologically).
# shellcheck disable=SC2012
ls -1d "$BACKUP_ROOT"/repo-* 2>/dev/null | sort -r | tail -n +"$((KEEP_BACKUPS + 1))" | while IFS= read -r old; do
  rm -rf "$old"
done

llama_after="$(llama_pids)"
if [ -n "$llama_before" ]; then
  if [ "$llama_before" = "$llama_after" ]; then
    progress 95 "llama-server kept running (pid ${llama_after% })"
  else
    progress 95 "llama-server pid changed (${llama_before% } -> ${llama_after:-none})"
  fi
fi
progress 100 "Daemon $running installed"
printf 'ASTRA_SYNC_OK|%s\n' "$running"
