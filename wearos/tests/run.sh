#!/usr/bin/env bash
# Host tests for the pure logic (codec, Type 4, crypto, TOTP, tag tools).
set -euo pipefail
cd "$(dirname "$0")/.."
JAVA_HOME="${JAVA_HOME:-$HOME/workspace/toolchains/jdk-17}"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
"$JAVA_HOME/bin/javac" -encoding UTF-8 -source 8 -target 8 -d "$OUT" \
  app/src/main/java/dev/triksik/wristnfc/NdefCodec.java \
  app/src/main/java/dev/triksik/wristnfc/Type4Tag.java \
  app/src/main/java/dev/triksik/wristnfc/SecretCrypto.java \
  app/src/main/java/dev/triksik/wristnfc/Totp.java \
  app/src/main/java/dev/triksik/wristnfc/TagTools.java \
  app/src/main/java/dev/triksik/wristnfc/FunTools.java \
  tests/TestMain.java
"$JAVA_HOME/bin/java" -cp "$OUT" dev.triksik.wristnfc.TestMain
