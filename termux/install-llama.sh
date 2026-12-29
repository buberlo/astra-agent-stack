#!/usr/bin/env bash
# Build the fastest usable llama-server, keeping the previous binary until verified.
set -euo pipefail

ASTRA_HOME="${ASTRA_HOME:-$HOME/.astra-agent-stack}"
INSTALL_PREFIX="${INSTALL_PREFIX:-$ASTRA_HOME}"
BUILD_DIR="${BUILD_DIR:-$ASTRA_HOME/build/llama.cpp}"
PREFIX="${PREFIX:-/data/data/com.termux/files/usr}"
# Qwen4 SSD/MoE offload requires llama.cpp b13758 or newer.
LLAMA_TAG="${LLAMA_TAG:-master}"
cores=$(nproc 2>/dev/null || echo 4)
JOBS="${JOBS:-$((cores < 4 ? cores : 4))}"
[[ "$JOBS" =~ ^[1-9][0-9]*$ ]] || { echo "Invalid JOBS"; exit 1; }

progress() { printf 'ASTRA_PROGRESS|llama-build|%s|%s\n' "$1" "$2"; }
progress 0 "Preparing llama.cpp build"
mkdir -p "$INSTALL_PREFIX/bin" "$ASTRA_HOME/state" "$(dirname "$BUILD_DIR")"
if [[ ! -d "$BUILD_DIR/.git" ]]; then
  git clone --depth 1 --branch "$LLAMA_TAG" https://github.com/ggml-org/llama.cpp.git "$BUILD_DIR"
else
  if git -C "$BUILD_DIR" fetch --depth 1 origin "$LLAMA_TAG"; then
    git -C "$BUILD_DIR" checkout --detach FETCH_HEAD
  else
    progress 5 "Could not fetch $LLAMA_TAG, using existing checkout"
  fi
fi

hexagon_available() {
  local sdk="${HEXAGON_SDK_ROOT:-}"
  [[ -n "$sdk" && -d "$sdk" ]] || return 1
  [[ -f /vendor/lib64/libcdsprpc.so || -n "$(find "$sdk" -name libcdsprpc.so -print -quit)" ]] || return 1
  [[ -n "$(find "$sdk" -name 'dspqueue*.h' -print -quit)" ]] || return 1
  grep -riqE 'option\([[:space:]]*GGML_HEXAGON' "$BUILD_DIR/ggml"
}

tiers=()
if ! command -v glslc >/dev/null && command -v pkg >/dev/null; then
  pkg install -y shaderc || progress 10 "Could not install shaderc"
fi
if command -v glslc >/dev/null && [[ -f "$PREFIX/lib/libvulkan.so" && -d "$PREFIX/include/vulkan" ]]; then
  if hexagon_available; then tiers+=(hexagon); fi
  tiers+=(vulkan)
fi
tiers+=(cpu cpu-portable)

build_tier() {
  local tier=$1 dir=$2 vk=OFF hex=OFF native=ON
  local extra=()
  if [[ "$tier" == hexagon ]]; then hex=ON; fi
  if [[ "$tier" == vulkan || "$tier" == hexagon ]]; then
    vk=ON
    extra+=("-DVulkan_INCLUDE_DIR=$PREFIX/include" "-DVulkan_LIBRARY=$PREFIX/lib/libvulkan.so"
            "-DVulkan_GLSLC_EXECUTABLE=$(command -v glslc)")
  elif [[ "$tier" == cpu-portable ]]; then
    native=OFF
    extra+=(-DCMAKE_C_FLAGS=-march=armv8.2-a+dotprod+i8mm+fp16 -DCMAKE_CXX_FLAGS=-march=armv8.2-a+dotprod+i8mm+fp16)
  fi
  cmake -S "$BUILD_DIR" -B "$dir" -G Ninja -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF \
    -DLLAMA_CURL=OFF -DGGML_NATIVE="$native" -DGGML_HEXAGON="$hex" -DGGML_VULKAN="$vk" "${extra[@]}" || return 1
  cmake --build "$dir" --target llama-server -j"$JOBS" || return 1
  "$dir/bin/llama-server" --version || return 1
  devices=$("$dir/bin/llama-server" --list-devices 2>&1) || return 1
  case "$tier" in
    hexagon) grep -Eiq 'HTP|Hexagon|DSP' <<<"$devices" ;;
    vulkan) grep -Eiq 'Vulkan[0-9]|Adreno' <<<"$devices" ;;
    *) return 0 ;;
  esac
}

binary="$INSTALL_PREFIX/bin/llama-server"
stage=$(mktemp -d "$INSTALL_PREFIX/bin/.llama.XXXXXX")
manifest=$(mktemp "$ASTRA_HOME/state/.backend.XXXXXX")
trap 'rm -rf "$stage"; rm -f "$manifest"' EXIT
pct=15
for tier in "${tiers[@]}"; do
  progress "$pct" "Building $tier with $JOBS jobs"
  dir=$(mktemp -d "$BUILD_DIR/build-$tier.XXXXXX")
  if build_tier "$tier" "$dir"; then
    backend=${tier%-portable}
    progress 90 "Installing verified $backend build"
    install -m 755 "$dir/bin/llama-server" "$stage/llama-server"
    if ! help_text=$(timeout 5 "$stage/llama-server" --help 2>&1) || [[ ! "$help_text" =~ [^[:space:]] ]]; then
      progress 90 "Help probe failed for $tier"
      rm -rf "$dir"
      continue
    fi
    mtime=$(python3 -c 'import os, sys; print(os.stat(sys.argv[1]).st_mtime_ns)' "$stage/llama-server")
    jq -n --arg help "$help_text" --arg mtime "$mtime" --argjson size "$(stat -c %s "$stage/llama-server")" \
      --arg backend "$backend" --arg commit "$(git -C "$BUILD_DIR" rev-parse --short HEAD)" \
      --arg devices "$devices" --arg binary "$binary" \
      'def supports($flag): $help | test("(^|[[:space:],])--" + $flag + "([[:space:],=]|$)");
       def override: supports("override-tensor") or ($help | test("(^|[[:space:],])-ot([[:space:],=]|$)"));
       {binary_mtime_ns:$mtime,binary_size:$size,capabilities:{
          supports_override_tensor:override,
          supports_moe_cache_fit:supports("moe-cache-fit"),
          supports_moe_cache_host_mib:supports("moe-cache-host-mib"),
          supports_lazy_mode:supports("lazy-mode"),
          supports_load_mode:supports("load-mode"),
          supports_ple:supports("ple"),
          supports_qwen4:(supports("load-mode") and supports("lazy-mode") and supports("moe-cache-fit") and override)
        },backend:$backend,tier_built:$backend,tier_requested:"auto",commit:$commit,binary:$binary,
        built_at:(now|floor),backends_detected:($devices|split("\n"))}' > "$manifest"
    mv -f "$stage/llama-server" "$binary"
    mv -f "$manifest" "$ASTRA_HOME/state/backend.json"
    cp "$ASTRA_HOME/state/backend.json" "$ASTRA_HOME/state/llama-build.json"
    rm -rf "$dir"
    echo "ASTRA_LLAMA_BACKEND|$backend"
    echo "ASTRA_LLAMA_INSTALL|$binary"
    progress 100 "Installed $backend build"
    exit 0
  fi
  rm -rf "$dir"
  progress "$pct" "$tier build or verification failed"
  pct=$((pct+20))
done
echo "No working llama-server build" >&2
exit 1
