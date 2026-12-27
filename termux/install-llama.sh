#!/usr/bin/env bash
# Build and install llama.cpp llama-server for SM8750 (ARM64) with Hexagon/Vulkan/CPU fallback.
set -euo pipefail

ASTRA_HOME="${ASTRA_HOME:-$HOME/.astra-agent-stack}"
INSTALL_PREFIX="${INSTALL_PREFIX:-$ASTRA_HOME}"
BUILD_DIR="${BUILD_DIR:-$ASTRA_HOME/build/llama.cpp}"
LLAMA_TAG="${LLAMA_TAG:-master}"
JOBS="${JOBS:-$(nproc 2>/dev/null || echo 4)}"

progress() {
  local percent="${1:?}" msg="${2:?}"
  printf 'ASTRA_PROGRESS|llama-build|%s|%s\n' "$percent" "$msg"
}

hexagon_available() {
  [[ -n "${HEXAGON_SDK_ROOT:-}" && -d "${HEXAGON_SDK_ROOT}" ]] || return 1
  [[ -f "${HEXAGON_SDK_ROOT}/libs/libcdsprpc.so" || -f "/vendor/lib64/libcdsprpc.so" ]] || return 1
  return 0
}

progress "0" "Preparing llama.cpp build environment"
mkdir -p "$BUILD_DIR" "$INSTALL_PREFIX/bin"

if [[ ! -d "$BUILD_DIR/.git" ]]; then
  progress "5" "Cloning ggml-org/llama.cpp"
  git clone --depth 1 --branch "$LLAMA_TAG" https://github.com/ggml-org/llama.cpp.git "$BUILD_DIR" 2>/dev/null || \
    git clone --depth 1 https://github.com/ggml-org/llama.cpp.git "$BUILD_DIR"
else
  progress "8" "Updating llama.cpp"
  git -C "$BUILD_DIR" pull --ff-only || true
fi

CMAKE_EXTRA=()
BACKEND_CHOSEN="cpu"

if hexagon_available; then
  progress "15" "Hexagon SDK detected — configuring ggml-hexagon (dspqueue)"
  CMAKE_EXTRA+=(-DGGML_HEXAGON=ON)
  BACKEND_CHOSEN="hexagon"
else
  progress "15" "Hexagon SDK not found — will use Vulkan + native CPU"
  CMAKE_EXTRA+=(-DGGML_HEXAGON=OFF)
fi

# Always enable Vulkan on Adreno 830 when headers are present.
if pkg list-installed 2>/dev/null | grep -q vulkan-loader-android || [[ -f "$PREFIX/lib/libvulkan.so" ]]; then
  CMAKE_EXTRA+=(-DGGML_VULKAN=ON)
  if [[ "$BACKEND_CHOSEN" != "hexagon" ]]; then
    BACKEND_CHOSEN="vulkan"
  fi
else
  CMAKE_EXTRA+=(-DGGML_VULKAN=OFF)
  if [[ "$BACKEND_CHOSEN" != "hexagon" ]]; then
    BACKEND_CHOSEN="cpu"
  fi
fi

CMAKE_EXTRA+=(
  -DGGML_NATIVE=ON
  -DLLAMA_CURL=ON
  -DCMAKE_BUILD_TYPE=Release
  -DCMAKE_INSTALL_PREFIX="$INSTALL_PREFIX"
  -DBUILD_SHARED_LIBS=OFF
)

progress "25" "Running CMake (${BACKEND_CHOSEN} primary)"
cmake -S "$BUILD_DIR" -B "$BUILD_DIR/build" -G Ninja "${CMAKE_EXTRA[@]}"

progress "40" "Compiling (jobs=$JOBS)"
cmake --build "$BUILD_DIR/build" --target llama-server -j"$JOBS"

progress "90" "Installing llama-server to $INSTALL_PREFIX/bin"
cmake --install "$BUILD_DIR/build" --component llama-server 2>/dev/null || \
  install -m 755 "$BUILD_DIR/build/bin/llama-server" "$INSTALL_PREFIX/bin/llama-server"

echo "ASTRA_LLAMA_BACKEND|$BACKEND_CHOSEN"
echo "ASTRA_LLAMA_INSTALL|$INSTALL_PREFIX/bin/llama-server"
progress "100" "llama-server build complete (backend preference: $BACKEND_CHOSEN)"