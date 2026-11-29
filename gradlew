#!/usr/bin/env sh
# Bootstrap local do Gradle 8.11.1 com verificação SHA-256.
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
BASE="${GRADLE_USER_HOME:-$HOME/.gradle}/terraria-wrapper"
CACHE="$BASE/gradle-8.11.1"
URL="https://services.gradle.org/distributions/gradle-8.11.1-bin.zip"
EXPECTED="f397b287023acdba1e9f6fc5ea72d22dd63669d59ed4a289a29b1a76eee151c6"
if [ ! -x "$CACHE/bin/gradle" ]; then
  mkdir -p "$BASE"
  TMP=$(mktemp -d "$BASE/download.XXXXXXXX")
  trap 'rm -rf "$TMP"' EXIT HUP INT TERM
  if command -v curl >/dev/null 2>&1; then curl -fL "$URL" -o "$TMP/gradle.zip"; elif command -v wget >/dev/null 2>&1; then wget -O "$TMP/gradle.zip" "$URL"; else echo 'curl ou wget é necessário' >&2; exit 1; fi
  if command -v sha256sum >/dev/null 2>&1; then ACTUAL=$(sha256sum "$TMP/gradle.zip" | cut -d' ' -f1); elif command -v shasum >/dev/null 2>&1; then ACTUAL=$(shasum -a 256 "$TMP/gradle.zip" | cut -d' ' -f1); else echo 'sha256sum ou shasum é necessário' >&2; exit 1; fi
  [ "$ACTUAL" = "$EXPECTED" ] || { echo 'SHA-256 do Gradle inválido' >&2; exit 1; }
  unzip -q "$TMP/gradle.zip" -d "$TMP"
  if [ ! -x "$CACHE/bin/gradle" ]; then mv "$TMP/gradle-8.11.1" "$CACHE"; fi
fi
exec "$CACHE/bin/gradle" -p "$ROOT" "$@"
