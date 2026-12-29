#!/usr/bin/env bash
# Launch llama-server tuned for 12 GB RAM agentic workloads on RedMagic Astra.
set -euo pipefail

ASTRA_HOME="${ASTRA_HOME:-$HOME/.astra-agent-stack}"
BIN="${LLAMA_SERVER_BIN:-$ASTRA_HOME/bin/llama-server}"
MODEL="${MODEL:-}"
BACKEND="${BACKEND:-cpu}"
CTX_SIZE="${CTX_SIZE:-8192}"
KV_CACHE="${KV_CACHE:-q8_0}"
HOST="${HOST:-127.0.0.1}"
PORT="${PORT:-8080}"
SSD_MODE=auto
MOE_FIT=on
LAZY=on
HOST_MIB=0
PLE=""
SESSION="${LLAMA_TMUX_SESSION:-astra-llama}"
NGL="${N_GPU_LAYERS:-99}"
PARALLEL="${PARALLEL:-1}"
THREADS="${THREADS:-6}"
THREADS_BATCH="${THREADS_BATCH:-6}"
LLAMA_DEVICE="${LLAMA_DEVICE-none}"
LLAMA_REASONING_BUDGET="${LLAMA_REASONING_BUDGET:-0}"
mkdir -p "$ASTRA_HOME/logs"

usage() {
  cat <<EOF
Usage: $0 --model PATH [options]
  --backend hexagon|vulkan|cpu   Inference backend hint (default: $BACKEND)
  --ctx-size N                   Context size (default: $CTX_SIZE)
  --kv-cache TYPE                KV cache quant (default: $KV_CACHE)
  --parallel N                   Server slots (default: $PARALLEL)
  --threads N                    Generation threads (default: $THREADS)
  --threads-batch N              Prompt threads (default: $THREADS_BATCH)
  --ssd-offload-mode auto|on|off  Auto detects Qwen4-35B-A3B (requires b13758+)
  --moe-cache-fit on|off          Fit MoE cache (default: on)
  --lazy-mode on|off              Lazy loading (default: on)
  --moe-cache-host-mib N          Host cache in MiB (0 = Auto)
  --ple PATH                      Per-layer embeddings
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
    --host) HOST="$2"; shift 2 ;;
    --parallel) PARALLEL="$2"; shift 2 ;;
    --threads-batch) THREADS_BATCH="$2"; shift 2 ;;
    --threads) THREADS="$2"; shift 2 ;;
    --n-gpu-layers) NGL="$2"; shift 2 ;;
    --ssd-offload-mode) SSD_MODE="$2"; shift 2 ;;
    --moe-cache-fit) MOE_FIT="$2"; shift 2 ;;
    --lazy-mode) LAZY="$2"; shift 2 ;;
    --moe-cache-host-mib) HOST_MIB="${2:-0}"; shift 2 ;;
    --ple) PLE="$2"; shift 2 ;;
    --port) PORT="$2"; shift 2 ;;
    -h|--help) usage ;;
    *) echo "Unknown arg: $1"; usage ;;
  esac
done

[[ -n "$MODEL" && -f "$MODEL" ]] || { echo "MODEL not found: $MODEL"; exit 1; }
[[ -x "$BIN" ]] || BIN="$(command -v llama-server || true)"
[[ -n "$BIN" && -x "$BIN" ]] || { echo "llama-server not found. Run install-llama.sh first."; exit 1; }

if [[ -f "$ASTRA_HOME/state/backend.json" ]]; then
  built=$(jq -r .backend "$ASTRA_HOME/state/backend.json") || built=""
  case "$BACKEND:$built" in
    hexagon:vulkan|hexagon:cpu|vulkan:cpu)
      echo "Using installed backend $built instead of $BACKEND" >&2
      BACKEND="$built" ;;
  esac
fi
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
    if [[ -n "$LLAMA_DEVICE" && "$LLAMA_DEVICE" != auto ]]; then
      GPU_ARGS+=(--device "$LLAMA_DEVICE")
    fi
    GPU_ARGS+=(--n-gpu-layers 0)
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
  --parallel "$PARALLEL"
  --threads "$THREADS"
  --threads-batch "$THREADS_BATCH"
  "${GPU_ARGS[@]}"
)

[[ "$SSD_MODE" =~ ^(auto|on|off)$ && "$MOE_FIT" =~ ^(on|off)$ &&
   "$LAZY" =~ ^(on|off)$ && "$HOST_MIB" =~ ^[0-9]+$ ]] || usage
if [[ "$MOE_FIT" == off && ! "$HOST_MIB" =~ ^0+$ ]]; then
  echo "--moe-cache-host-mib requires --moe-cache-fit on" >&2
  exit 1
fi
if [[ -n "$PLE" ]]; then
  MODELS_DIR=${MODELS_DIR:-$ASTRA_HOME/models}
  [[ "$PLE" == /* ]] || PLE="$MODELS_DIR/$PLE"
  if [[ "$PLE" == *,* || "$PLE" =~ [[:cntrl:]] || "/${PLE//\\//}/" == */../* ||
        -L "$PLE" || ! -f "$PLE" || ! -r "$PLE" ]]; then
    echo "Invalid PLE path" >&2
    exit 1
  fi
  PLE=$(realpath -e -- "$PLE")
  [[ "$PLE" == "$(realpath "$MODELS_DIR")/"* || "$PLE" == "$(realpath "$ASTRA_HOME")/"* ]] || exit 1
fi
name=${MODEL##*/}
active=false
if [[ "$SSD_MODE" == on || ( "$SSD_MODE" == auto && "${name,,}" == *qwen4-35b-a3b* ) ]]; then
  active=true
fi
help_text=""
if $active || [[ "$LLAMA_REASONING_BUDGET" != off ]]; then
  help_text=$(timeout -k 1 5 "$BIN" --help 2>&1) || help_text=""
fi
supports() { grep -Eq "(^|[[:space:],])$1([[:space:],=]|$)" <<<"$help_text"; }
if [[ "$LLAMA_REASONING_BUDGET" != off ]] && supports --reasoning-budget; then
  CMD+=(--reasoning-budget "$LLAMA_REASONING_BUDGET")
fi
if $active; then
  required=(--load-mode --lazy-mode)
  override=""
  if [[ "${name,,}" == *qwen4-35b-a3b* ]]; then
    override=-ot
    if ! supports -ot && supports --override-tensor; then override=--override-tensor; fi
    required+=("$override")
  fi
  [[ "$MOE_FIT" == off ]] || required+=(--moe-cache-fit)
  [[ "$HOST_MIB" =~ ^0+$ ]] || required+=(--moe-cache-host-mib)
  [[ -z "$PLE" ]] || required+=(--ple)
  for flag in "${required[@]}"; do
    supports "$flag" || { echo "Missing $flag. Rebuild llama-server with llama.cpp b13758+." >&2; exit 1; }
  done
  CMD+=(--load-mode mmap)
  CMD+=(--lazy-mode "$LAZY")
  [[ -z "$override" ]] || CMD+=("$override" per_layer_token_embd=CPU)
  [[ "$MOE_FIT" == off ]] || CMD+=(--moe-cache-fit)
  [[ "$HOST_MIB" =~ ^0+$ ]] || CMD+=(--moe-cache-host-mib "$HOST_MIB")
  [[ -z "$PLE" ]] || CMD+=(--ple "$PLE")
fi

RUN_INLINE() {
  termux-wake-lock || true
  exec "${CMD[@]}"
}

RUN_TMUX() {
  if tmux has-session -t "$SESSION" 2>/dev/null; then
    echo "Stopping existing tmux session: $SESSION"
    tmux kill-session -t "$SESSION" || true
  fi
  local cmd_str
  cmd_str=$(printf '%q ' "${CMD[@]}")
  local logfile
  printf -v logfile %q "$ASTRA_HOME/logs/llama-server.log"
  tmux new-session -d -s "$SESSION" bash -lc "termux-wake-lock || true; exec ${cmd_str} >>$logfile 2>&1"
  echo "llama-server started in tmux session $SESSION (backend=$BACKEND port=$PORT)"
}

if [[ "${ASTRA_LLAMA_FOREGROUND:-}" == "1" ]]; then
  RUN_INLINE
else
  RUN_TMUX
fi
