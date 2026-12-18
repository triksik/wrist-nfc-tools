#!/usr/bin/env bash
# Manual APK build — no Gradle needed. The app is a handful of Java files with zero
# dependencies, so aapt2 + javac + d8 + apksigner is the whole pipeline.
# Expects: JDK 17 and an Android SDK with platform 30 + build-tools.
# Override locations with JAVA_HOME / ANDROID_SDK_ROOT if yours differ.
set -euo pipefail
cd "$(dirname "$0")"

JAVA_HOME="${JAVA_HOME:-$HOME/workspace/toolchains/jdk-17}"
SDK="${ANDROID_SDK_ROOT:-$HOME/workspace/toolchains/android}"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

ANDROID_JAR="$SDK/platforms/android-30/android.jar"   # API 30 = Wear OS 3.5
[ -f "$ANDROID_JAR" ] || ANDROID_JAR="$SDK/platforms/android-11/android.jar"
BT="$SDK/build-tools/android-11"
[ -d "$BT" ] || BT="$SDK/build-tools/30.0.3"
[ -d "$BT" ] || BT="$(ls -d "$SDK"/build-tools/*/ 2>/dev/null | sort -V | tail -1)"
BT="${BT%/}"

# Launcher icons are generated, not committed (no binaries in repo).
if [ ! -f app/src/main/res/mipmap-xxxhdpi/ic_launcher.png ]; then
  python3 tools/make_icon.py
fi

OUT=build
rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "== aapt2 compile/link"
"$BT/aapt2" compile --dir app/src/main/res -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$ANDROID_JAR" \
  --manifest app/src/main/AndroidManifest.xml \
  --java "$OUT/gen" "$OUT/res.zip"

echo "== javac"
find app/src/main/java "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
# -classpath, not -bootclasspath: the android.jar stub has no
# LambdaMetafactory for javac to resolve lambdas against. ART runs
# lambdas natively from API 26 (our minSdk), and d8 is told --min-api 26.
# Trade-off: javac will not catch accidental use of JDK-only APIs, so
# keep imports to android.* and the old java.* basics.
javac -encoding UTF-8 -source 8 -target 8 -classpath "$ANDROID_JAR" \
  -d "$OUT/classes" @"$OUT/sources.txt"

echo "== d8"
"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class')

echo "== package + sign (debug key)"
cd "$OUT/dex" && zip -q ../unsigned.apk classes.dex && cd ../..
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
if [ ! -f debug.keystore ]; then
  keytool -genkeypair -keystore debug.keystore -alias debug \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass android -keypass android -dname "CN=Wrist NFC Tools Debug"
fi
"$BT/apksigner" sign --ks debug.keystore --ks-pass pass:android \
  --key-pass pass:android --out wrist-nfc-tools.apk "$OUT/aligned.apk"
"$BT/apksigner" verify wrist-nfc-tools.apk
ls -lh wrist-nfc-tools.apk
echo "Done: wrist-nfc-tools.apk"
