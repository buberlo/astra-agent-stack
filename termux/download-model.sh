#!/usr/bin/env bash
# Resumable Hugging Face GGUF downloads with structured progress for daemon/UI.
set -euo pipefail

ASTRA_HOME="${ASTRA_HOME:-$HOME/.astra-agent-stack}"
MODELS_DIR="${MODELS_DIR:-$ASTRA_HOME/models}"

progress() {
  local model_id="${1:?}" percent="${2:?}" msg="${3:?}"
  printf 'ASTRA_PROGRESS|model-download|%s|%s|%s\n' "$model_id" "$percent" "$msg"
}

# Curated defaults for ~12 GB RAM agentic tool-calling (Q4_K_M / Q4_0).
declare -A CATALOG=(
  ["qwen3-4b-instruct-q4"]="https://huggingface.co/Qwen/Qwen3-4B-Instruct-2507-GGUF/resolve/main/Qwen3-4B-Instruct-2507-Q4_K_M.gguf"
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

download_one() {
  local model_id="$1"
  local url="${2:-}"
  if [[ -z "$url" && -n "${CATALOG[$model_id]+x}" ]]; then
    url="${CATALOG[$model_id]}"
  fi
  [[ -n "$url" ]] || { echo "Unknown model id: $model_id"; exit 1; }

  mkdir -p "$MODELS_DIR"
  local fname
  fname="$(basename "${url%%\?*}")"
  local dest="$MODELS_DIR/${model_id}__${fname}"
  local partial="$dest.part"

  progress "$model_id" "0" "Starting download"

  if [[ -f "$dest" ]]; then
    progress "$model_id" "100" "Already present: $dest"
    echo "ASTRA_MODEL_PATH|$model_id|$dest"
    return 0
  fi

  # HEAD for size when possible
  local total=0
  total=$(curl -fsI -L "$url" | awk '/[Cc]ontent-[Ll]ength/ {print $2}' | tr -d '\r' || echo 0)

  curl -fL --continue-at - "$url" -o "$partial" &
  local curl_pid=$!

  while kill -0 "$curl_pid" 2>/dev/null; do
    local cur=0
    if [[ -f "$partial" ]]; then
      cur=$(stat -c%s "$partial" 2>/dev/null || stat -f%z "$partial" 2>/dev/null || echo 0)
    fi
    local pct=0
    if [[ "$total" -gt 0 ]]; then
      pct=$((cur * 100 / total))
    fi
    progress "$model_id" "$pct" "Downloaded ${cur} bytes"
    sleep 1
  done
  wait "$curl_pid"

  mv -f "$partial" "$dest"
  progress "$model_id" "100" "Complete: $dest"
  echo "ASTRA_MODEL_PATH|$model_id|$dest"
}

usage() {
  echo "Usage: $0 list | download <id> [url]"
  exit 1
}

case "${1:-}" in
  list) list_catalog ;;
  download) [[ $# -ge 2 ]] || usage; download_one "$2" "${3:-}" ;;
  *) usage ;;
esac