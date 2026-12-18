#!/usr/bin/env bash
# Render host-side previews of the AsteroidOS-style Wear UI
# (home/profiles/saved-tags/toolbox/totp at 800x800) from the exact
# mesh + icon geometry the watch draws. Output: preview/*.png
set -euo pipefail
cd "$(dirname "$0")/.."
JAVA_HOME="${JAVA_HOME:-$HOME/workspace/toolchains/jdk-17}"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
"$JAVA_HOME/bin/javac" -encoding UTF-8 -d "$OUT" \
  app/src/main/java/dev/triksik/wristnfc/MeshGeometry.java \
  app/src/main/java/dev/triksik/wristnfc/IconGeometry.java \
  tools/preview/AsteroidPreview.java
"$JAVA_HOME/bin/java" -Djava.awt.headless=true -cp "$OUT" \
  dev.triksik.wristnfc.AsteroidPreview preview
ls -lh preview/
