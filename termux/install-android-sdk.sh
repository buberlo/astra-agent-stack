#!/usr/bin/env bash
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive

progress() { printf 'ASTRA_PROGRESS|android-sdk|%s|%s\n' "$1" "$2"; }
force=${ASTRA_FORCE_REINSTALL:-0}
if [[ ${1:-} == --force ]]; then force=1; fi
jar=${ASTRA_ANDROID_JAR:-$HOME/android-sdk/android.jar}
key=${ASTRA_ANDROID_KEYSTORE:-$HOME/astra-debug.jks}
progress 0 "Checking free space"
free_kb=$(df -Pk "$HOME" | awk 'END {print $4}')
if (( free_kb < 350 * 1024 )); then
  echo "Android SDK installation requires at least 350 MB free." >&2
  exit 1
fi

progress 10 "Installing Android build tools"
pkg install -y openjdk-17 aapt2 d8 apksigner unzip curl
if ! command -v zipalign >/dev/null; then
  pkg install -y aapt || true
fi

progress 55 "Preparing local debug key"
mkdir -p "$(dirname "$jar")" "$(dirname "$key")"
if [[ ! -f "$key" ]]; then
  keytool -genkeypair -noprompt -keystore "$key" -storetype JKS -alias astradebug \
    -storepass astradebug -keypass astradebug -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Astra Debug,O=Astra,C=US"
fi

valid_jar() {
  unzip -tq "$1" >/dev/null 2>&1 && unzip -tq "$1" android/app/Activity.class >/dev/null 2>&1
}
if [[ $force == 1 || ! -f "$jar" ]] || ! valid_jar "$jar"; then
  progress 65 "Downloading Android 35 platform"
  tmp=$(mktemp -d "$(dirname "$jar")/.platform.XXXXXX")
  trap 'rm -rf "$tmp"' EXIT
  curl -fsSL --retry 3 -o "$tmp/platform.zip" https://dl.google.com/android/repository/platform-35_r02.zip
  progress 90 "Verifying Android 35 library"
  unzip -p "$tmp/platform.zip" android-35/android.jar > "$tmp/android.jar"
  valid_jar "$tmp/android.jar" || { echo "Invalid Android library" >&2; exit 1; }
  mv -f "$tmp/android.jar" "$jar"
fi
progress 100 "Android SDK installed"
