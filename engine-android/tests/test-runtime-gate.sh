#!/usr/bin/env bash
set -euo pipefail
HERE="$(cd "$(dirname "$0")/.." && pwd)"
CC_BIN="${CC:-$(command -v gcc || command -v clang || true)}"
[[ -n "$CC_BIN" ]] || { echo "FAIL: gcc/clang not installed" >&2; exit 2; }
TMP="$(mktemp -d "${TMPDIR:-/tmp}/terraria-gate-test.XXXXXX")"
trap 'rm -rf "$TMP"' EXIT
"$CC_BIN" -std=c11 -Wall -Wextra -Wformat=2 -Werror \
  -I"$HERE/tests/jni-stub" \
  "$HERE/native/mono_server_host.c" "$HERE/tests/runtime_gate_test.c" \
  -o "$TMP/runtime-gate-test"
"$TMP/runtime-gate-test"
