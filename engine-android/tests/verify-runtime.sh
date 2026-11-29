#!/usr/bin/env bash
set -euo pipefail
HERE="$(cd "$(dirname "$0")/.." && pwd)"
LIBDIR="$HERE/runtime/arm64-v8a"
READELF_BIN="${READELF:-$(command -v llvm-readelf || command -v readelf || true)}"
EXPECTED_SHA="704f433de14a69f67e1eb098b4e2cdb1e35984741f8eeeb0975d6f8d2d6789a3"

if [[ -z "$READELF_BIN" ]]; then echo "FAIL: llvm-readelf/readelf not installed" >&2; exit 2; fi
[[ -s "$LIBDIR/libmonosgen-2.0.so" ]] || { echo "FAIL: Mono runtime library missing" >&2; exit 2; }
[[ -s "$HERE/runtime/LICENSE.TXT" && -s "$HERE/runtime/THIRD-PARTY-NOTICES.TXT" ]] || { echo "FAIL: runtime notices missing" >&2; exit 2; }
actual="$(sha256sum "$LIBDIR/libmonosgen-2.0.so" | cut -d' ' -f1)"
[[ "$actual" == "$EXPECTED_SHA" ]] || { echo "FAIL: libmonosgen SHA-256 mismatch: $actual" >&2; exit 1; }

for so in "$LIBDIR"/*.so; do
    [[ -e "$so" ]] || { echo "FAIL: no runtime libraries" >&2; exit 1; }
    header="$("$READELF_BIN" -h "$so")"
    grep -q 'ELF64' <<<"$header" || { echo "FAIL: not ELF64: $so" >&2; exit 1; }
    grep -q 'AArch64' <<<"$header" || { echo "FAIL: not AArch64: $so" >&2; exit 1; }
    program="$("$READELF_BIN" -lW "$so")"
    if grep -E '^  LOAD .* RWE([[:space:]]|$)' <<<"$program" >/dev/null; then
        echo "FAIL: executable+writable LOAD segment in $so" >&2; exit 1
    fi
    dynamic="$("$READELF_BIN" -d "$so")"
    if grep -E 'NEEDED.*(libpthread|libc\.so\.6|ld-linux|libstdc\+\+\.so\.6)' <<<"$dynamic" >/dev/null; then
        echo "FAIL: looks like a glibc/Linux dependency in $so" >&2; exit 1
    fi
    printf 'OK ELF AArch64, no RWE LOAD: %s\n' "$(basename "$so")"
done

for symbol in mono_jit_init_version mono_config_parse mono_set_dirs mono_domain_assembly_open mono_jit_exec; do
    "$READELF_BIN" -Ws "$LIBDIR/libmonosgen-2.0.so" | grep -E "[[:space:]]${symbol}$" >/dev/null || {
        echo "FAIL: missing Mono API symbol $symbol" >&2; exit 1;
    }
done
printf 'OK SHA-256 pinned: %s\n' "$actual"
printf 'OK reference pack symbols/notices audited; export presence does not imply supported embedding.\n'
printf 'REFERENCE ONLY: build does not link/package this pack; no Android load, Mono init, JIT or Terraria execution tested.\n'
