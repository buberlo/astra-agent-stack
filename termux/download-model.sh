#!/usr/bin/env bash
# Resumable Hugging Face GGUF downloads with structured progress for daemon/UI.
set -euo pipefail

ASTRA_HOME="${ASTRA_HOME:-$HOME/.astra-agent-stack}"
MODELS_DIR="${MODELS_DIR:-$ASTRA_HOME/models}"

progress() {
  local model_id="${1:?}" percent="${2:?}" msg="${3:?}"
  printf 'ASTRA_PROGRESS|model-download|%s|%s: %s\n' "$percent" "$model_id" "$msg"
}

# Curated defaults for ~12 GB RAM agentic tool-calling (Q4_K_M / Q4_0).
declare -A CATALOG=(
  ["qwen2.5-coder-3b-instruct-q4"]="https://huggingface.co/Qwen/Qwen2.5-Coder-3B-Instruct-GGUF/resolve/main/qwen2.5-coder-3b-instruct-q4_k_m.gguf"
  ["qwen3-4b-instruct-q4"]="https://huggingface.co/unsloth/Qwen3-4B-Instruct-2507-GGUF/resolve/main/Qwen3-4B-Instruct-2507-Q4_K_M.gguf"
  ["qwen25-coder-7b-q4"]="https://huggingface.co/Qwen/Qwen2.5-Coder-7B-Instruct-GGUF/resolve/main/qwen2.5-coder-7b-instruct-q4_k_m.gguf"
  ["llama32-3b-instruct-q4"]="https://huggingface.co/bartowski/Llama-3.2-3B-Instruct-GGUF/resolve/main/Llama-3.2-3B-Instruct-Q4_K_M.gguf"
  ["gemma3-4b-it-q4"]="https://huggingface.co/bartowski/gemma-3-4b-it-GGUF/resolve/main/gemma-3-4b-it-Q4_K_M.gguf"
)

list_catalog() {
  echo "ASTRA_MODEL_CATALOG_BEGIN"
  for id in "${!CATALOG[@]}"; do
    printf '%s\t%s\n' "$id" "${CATALOG[$id]}"
  done | sort
  echo "ASTRA_MODEL_CATALOG_END"
}

file_size() {
  stat -c%s "$1" 2>/dev/null || stat -f%z "$1"
}

file_sha256() {
  local digest
  digest=$(sha256sum < "$1") || return 1
  echo "${digest%% *}"
}

publish_model() {
  local model_id="$1" partial="$2" dest="$3" expected="$4"
  if [[ -n "$expected" ]]; then
    local actual
    progress "$model_id" "99" "Verifying SHA-256..."
    actual=$(file_sha256 "$partial")
    if [[ "$actual" != "$expected" ]]; then
      local message="SHA-256 mismatch: expected $expected got $actual"
      progress "$model_id" "99" "$message"
      echo "$message"
      rm -f "$partial"
      exit 4
    fi
    progress "$model_id" "99" "SHA-256 OK"
  fi
  mv -f "$partial" "$dest"
  progress "$model_id" "100" "Complete: $dest"
  echo "ASTRA_MODEL_PATH|$model_id|$dest"
}

download_one() {
  local model_id="$1"
  local url="${2:-}" expected="${3:-}"
  if [[ -n "$expected" && ! "$expected" =~ ^[0-9a-fA-F]{64}$ ]]; then
    echo "Invalid SHA-256: expected 64 hexadecimal characters"
    exit 1
  fi
  expected=${expected,,}
  [[ "$model_id" =~ ^[a-zA-Z0-9][a-zA-Z0-9_.-]*$ && "$model_id" != *__* ]] || exit 1
  if [[ -z "$url" && -n "${CATALOG[$model_id]+x}" ]]; then
    url="${CATALOG[$model_id]}"
  fi
  [[ -n "$url" ]] || { echo "Unknown model id: $model_id"; exit 1; }

  mkdir -p "$MODELS_DIR"
  local fname
  fname="$(basename "${url%%\?*}")"
  [[ "$url" == https://* && "$fname" == *.gguf ]] || exit 1
  local dest="$MODELS_DIR/${model_id}__${fname}"
  local partial="$dest.part"

  [[ ! -L "$dest" && ! -L "$partial" ]] || exit 1
  progress "$model_id" "0" "Starting download"

  if [[ -f "$dest" && -n "$expected" ]]; then
    local existing
    existing=$(file_sha256 "$dest")
    if [[ "$existing" != "$expected" ]]; then
      echo "SHA-256 mismatch for existing file, re-downloading"
      rm -f "$dest"
    fi
  fi
  if [[ -f "$dest" ]]; then
    progress "$model_id" "100" "Already present: $dest"
    echo "ASTRA_MODEL_PATH|$model_id|$dest"
    return 0
  fi

  # HEAD for size when possible
  local total
  total=$(curl --proto '=https' -fsI -L "$url" | awk '
    /^HTTP\// {n=0}
    tolower($1)=="content-length:" {n=$2}
    END {printf "%.0f",n+0}
  ') || total=0
  [[ "$total" =~ ^[0-9]+$ ]] || total=0

  local have=0
  if [[ -f "$partial" ]]; then
    have=$(file_size "$partial")
    # Appending cannot repair a bad header or an oversized partial.
    if (( have < 4 || (total > 0 && have > total) )) || [[ "$(head -c 4 "$partial")" != GGUF ]]; then
      progress "$model_id" "0" "Discarding invalid partial download and restarting"
      rm -f "$partial"
      have=0
    elif (( have == total )); then
      # Interrupted after the last byte but before the rename.
      publish_model "$model_id" "$partial" "$dest" "$expected"
      return 0
    fi
  fi
  if [[ "$total" -gt 0 ]]; then
    # Refuse early instead of filling /data mid-download; keep 512 MiB headroom.
    local need_kb=$(( (total - have) / 1024 + 524288 ))
    local free_kb
    free_kb=$({ df -Pk "$MODELS_DIR" 2>/dev/null || df -k "$MODELS_DIR" 2>/dev/null || true; } | awk 'NR==2 {print $4}' || true)
    if [[ "$free_kb" =~ ^[0-9]+$ && "$free_kb" -lt "$need_kb" ]]; then
      echo "Not enough free storage: need $((need_kb / 1024)) MiB incl. 512 MiB headroom, $((free_kb / 1024)) MiB free"
      exit 3
    fi
  fi

  curl --proto '=https' -fsSL --continue-at - "$url" -o "$partial" &
  local curl_pid=$!

  # Stop curl too when the daemon cancels the job (SIGTERM to the process group).
  trap 'kill "$curl_pid" 2>/dev/null; exit 143' TERM INT
  local prev=$have
  while kill -0 "$curl_pid" 2>/dev/null; do
    local cur=0
    if [[ -f "$partial" ]]; then
      cur=$(file_size "$partial" 2>/dev/null || echo 0)
    fi
    local pct=0
    if [[ "$total" -gt 0 ]]; then
      pct=$((cur >= total ? 99 : cur * 100 / total))
    fi
    progress "$model_id" "$pct" "$(awk -v c="$cur" -v t="$total" -v r="$((cur - prev))"       'BEGIN { g = 1073741824; m = 1048576; s = sprintf("%.2f", c / g); if (t > 0) s = s sprintf(" / %.2f", t / g); printf "%s GB · %.1f MB/s", s, (r > 0 ? r : 0) / m }')"
    prev=$cur
    sleep 1
  done
  trap - TERM INT
  wait "$curl_pid"

  [[ "$(head -c 4 "$partial")" == GGUF ]] || { echo "Invalid GGUF download"; exit 1; }
  local actual
  actual=$(file_size "$partial")
  if (( total > 0 && actual != total )); then
    echo "GGUF size mismatch: expected $total bytes, received $actual. Retry the download."
    exit 1
  fi
  publish_model "$model_id" "$partial" "$dest" "$expected"
}

usage() {
  echo "Usage: $0 list | download <id> [url] [sha256]"
  exit 1
}

case "${1:-}" in
  list) list_catalog ;;
  download) [[ $# -ge 2 ]] || usage; download_one "$2" "${3:-}" "${4:-}" ;;
  *) usage ;;
esac
