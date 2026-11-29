#!/usr/bin/env bash
set -euo pipefail
HERE="$(cd "$(dirname "$0")/.." && pwd)"
JAVA_HOME_DIR="${JAVA_HOME:-}"
JAVAC_BIN="${JAVAC:-$(command -v javac || true)}"
if [[ -z "$JAVAC_BIN" && -n "$JAVA_HOME_DIR" && -x "$JAVA_HOME_DIR/bin/javac" ]]; then
  JAVAC_BIN="$JAVA_HOME_DIR/bin/javac"
fi
if [[ -z "$JAVAC_BIN" ]]; then echo "FAIL: set JAVAC or install javac" >&2; exit 2; fi
if [[ -z "$JAVA_HOME_DIR" ]]; then JAVA_HOME_DIR="$(cd "$(dirname "$JAVAC_BIN")/.." && pwd)"; fi
[[ -f "$JAVA_HOME_DIR/include/jni.h" ]] || { echo "FAIL: JNI headers not found under JAVA_HOME=$JAVA_HOME_DIR" >&2; exit 2; }
TMP="$(mktemp -d "${TMPDIR:-/tmp}/terraria-engine-check.XXXXXX")"
trap 'rm -rf "$TMP"' EXIT

"$JAVAC_BIN" -Xlint:all -d "$TMP" \
  "$HERE/src/main/java/com/say/terrariamobileserver/engine/MonoServerBridge.java"
echo "OK Java bridge compiles against JDK APIs."

CC_BIN="${CC:-$(command -v gcc || command -v clang || true)}"
[[ -n "$CC_BIN" ]] || { echo "FAIL: gcc/clang not installed" >&2; exit 2; }
"$CC_BIN" -std=c11 -Wall -Wextra -Wformat=2 -Werror -fsyntax-only \
  -I"$JAVA_HOME_DIR/include" -I"$JAVA_HOME_DIR/include/linux" \
  "$HERE/native/mono_server_host.c"
echo "OK JNI C source passes host compiler syntax/warning checks (not an Android build)."
