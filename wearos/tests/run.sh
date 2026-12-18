#!/usr/bin/env bash
# Host tests for the pure logic (NdefCodec + Type4Tag). No Android needed.
set -euo pipefail
cd "$(dirname "$0")/.."
JAVA_HOME="${JAVA_HOME:-$HOME/workspace/toolchains/jdk-17}"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
"$JAVA_HOME/bin/javac" -encoding UTF-8 -source 8 -target 8 -d "$OUT" \
  app/src/main/java/dev/triksik/wristnfc/NdefCodec.java \
  app/src/main/java/dev/triksik/wristnfc/Type4Tag.java \
  tests/TestMain.java
"$JAVA_HOME/bin/java" -cp "$OUT" dev.triksik.wristnfc.TestMain
