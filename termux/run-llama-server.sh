#!/usr/bin/env bash
# Launch llama-server tuned for 12 GB RAM agentic workloads on RedMagic Astra.
set -euo pipefail

ASTRA_HOME="${ASTRA_HOME:-$HOME/.astra-agent-stack}"
BIN="${LLAMA_SERVER_BIN:-$ASTRA_HOME/bin/llama-server}"
MODEL="${MODEL:-}"
BACKEND="${BACKEND:-vulkan}"
CTX_SIZE="${CTX_SIZE:-8192}"
KV_CACHE="${KV_CACHE:-q8_0}"
HOST="${HOST:-127.0.0.1}"
PORT="${PORT:-8080}"
SESSION="${LLAMA_TMUX_SESSION:-astra-llama}"
NGL="${N_GPU_LAYERS:-99}"

usage() {
  cat <<EOF
Usage: $0 --model PATH [options]
  --backend hexagon|vulkan|cpu   Inference backend hint (default: $BACKEND)
  --ctx-size N                   Context size (default: $CTX_SIZE)
  --kv-cache TYPE                KV cache quant (default: $KV_CACHE)
  --port N                       Listen port (default: $PORT)
EOF
  exit 1
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --model) MODEL="$2"; shift 2 ;;
    --backend) BACKEND="$2"; shift 2 ;;
    --ctx-size) CTX_SIZE="$2"; shift 2 ;;
    --kv-cache) KV_CACHE="$2"; shift 2 ;;
    --port) PORT="$2"; shift 2 ;;
    -h|--help) usage ;;
    *) echo "Unknown arg: $1"; usage ;;
  esac
done

[[ -n "$MODEL" && -f "$MODEL" ]] || { echo "MODEL not found: $MODEL"; exit 1; }
[[ -x "$BIN" ]] || BIN="$(command -v llama-server || true)"
[[ -n "$BIN" && -x "$BIN" ]] || { echo "llama-server not found. Run install-llama.sh first."; exit 1; }

GPU_ARGS=()
case "$BACKEND" in
  hexagon)
    export GGML_HEXAGON=1
    GPU_ARGS=(--n-gpu-layers "$NGL")
    ;;
  vulkan)
    export GGML_VULKAN=1
    GPU_ARGS=(--n-gpu-layers "$NGL")
    ;;
  cpu)
    GPU_ARGS=(--n-gpu-layers 0)
    ;;
  *) echo "Invalid backend: $BACKEND"; exit 1 ;;
esac

CMD=(
  "$BIN"
  --host "$HOST"
  --port "$PORT"
  -m "$MODEL"
  --ctx-size "$CTX_SIZE"
  --jinja
  --cache-reuse 256
  --cache-type-k "$KV_CACHE"
  --cache-type-v "$KV_CACHE"
  --metrics
  --slots
  "${GPU_ARGS[@]}"
)

RUN_INLINE() {
  termux-wake-lock || true
  exec "${CMD[@]}"
}

RUN_TMUX() {
  termux-wake-lock || true
  if tmux has-session -t "$SESSION" 2>/dev/null; then
    echo "Stopping existing tmux session: $SESSION"
    tmux kill-session -t "$SESSION" || true
  fi
  local cmd_str
  cmd_str=$(printf '%q ' termux-wake-lock "${CMD[@]}")
  tmux new-session -d -s "$SESSION" bash -lc "${cmd_str} 2>&1 | tee -a '$ASTRA_HOME/logs/llama-server.log'"
  echo "llama-server started in tmux session $SESSION (backend=$BACKEND port=$PORT)"
}

if [[ "${ASTRA_LLAMA_FOREGROUND:-}" == "1" ]]; then
  RUN_INLINE
else
  RUN_TMUX
fi