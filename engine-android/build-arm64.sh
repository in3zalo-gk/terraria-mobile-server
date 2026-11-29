#!/usr/bin/env bash
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [[ -z "$NDK" || ! -f "$NDK/build/cmake/android.toolchain.cmake" ]]; then
  echo "ERROR: set ANDROID_NDK_HOME/ANDROID_NDK_ROOT to an installed Android NDK." >&2
  exit 2
fi
command -v cmake >/dev/null || { echo "ERROR: cmake is required." >&2; exit 2; }
cmake -S "$HERE/native" -B "$HERE/build/arm64-v8a" \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 \
  -DCMAKE_BUILD_TYPE=Release
cmake --build "$HERE/build/arm64-v8a" --parallel 2
STAGE="$HERE/build/apk-lib/arm64-v8a"
mkdir -p "$STAGE"
cp "$HERE/build/arm64-v8a/libterraria_mono_host.so" "$STAGE/"
printf 'Built diagnostic-only JNI shim: %s\n' "$STAGE/libterraria_mono_host.so"
printf 'Execution is intentionally refused; this is not an APK or a Terraria runtime.\n'
