#!/usr/bin/env bash
# Resumable Hugging Face GGUF downloads with structured progress for daemon/UI.
set -euo pipefail

ASTRA_HOME="${ASTRA_HOME:-$HOME/.astra-agent-stack}"
MODELS_DIR="${MODELS_DIR:-$ASTRA_HOME/models}"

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

  exec python3 -P -m astra_daemon.download_multi "$MODELS_DIR" "$model_id" "$url" "$expected"
}

usage() {
  echo "Usage: $0 list | download <id> [url] [sha256] | download-multi <id> <manifest.json>"
  exit 1
}

PYTHONPATH="$(dirname "$0")/../daemon${PYTHONPATH:+:$PYTHONPATH}"
export PYTHONPATH
[[ ! -L "$MODELS_DIR" ]] || { echo "Unsafe models directory" >&2; exit 1; }
case "${1:-}" in
  list) list_catalog ;;
  download-multi)
    [[ $# -eq 3 ]] || usage
    exec python3 -P -m astra_daemon.download_multi "$MODELS_DIR" "$2" "$3" ;;
  download) [[ $# -ge 2 ]] || usage; download_one "$2" "${3:-}" "${4:-}" ;;
  *) usage ;;
esac
