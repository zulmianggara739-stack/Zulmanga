#!/usr/bin/env bash
# Generic zulmeo extension build: kotlinc + d8 + aapt2 + apksigner.
# Host libs compileOnly; only our classes in dex (VerifyError lesson).
set -euo pipefail
cd "$(dirname "$0")"
SLUG="$(basename "$PWD")"
export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/jdk21}"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="${ANDROID_SDK:-$HOME/workspace/tools/android-sdk}"
BT="$SDK/build-tools/35.0.0"
ANDROID_JAR="$SDK/platforms/android-37.0/android.jar"
[ -f "$ANDROID_JAR" ] || ANDROID_JAR="$SDK/platforms/android-34/android.jar"
TOOLS="${EXT_TOOLS:-$HOME/workspace/zulmanga/extensions/tools}"
SHARED="${EXT_SHARED:-../shared}"
OUT=build
rm -rf "$OUT" && mkdir -p "$OUT/classes" "$OUT/dex"
if [ ! -f src/main/res/mipmap-xxxhdpi/ic_launcher.png ] && [ -f icon/ic_launcher.png.b64 ]; then
  mkdir -p src/main/res/mipmap-xxxhdpi
  base64 -d icon/ic_launcher.png.b64 > src/main/res/mipmap-xxxhdpi/ic_launcher.png
fi
VERSION=$(grep -o 'android:versionName="[^"]*"' src/main/AndroidManifest.xml | cut -d'"' -f2)
"$TOOLS/kotlinc/bin/kotlinc" \
  -cp "$ANDROID_JAR:$TOOLS/okhttp.jar:$TOOLS/okio.jar" \
  -d "$OUT/classes" \
  "$SHARED/stubs/Stubs.kt" "$SHARED/stubs/HttpSourceStub.kt" \
  $(find src/main/kotlin -name '*.kt')
rm -rf "$OUT/classes/eu"
"$BT/d8" --lib "$ANDROID_JAR" --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')
"$BT/aapt2" compile --dir src/main/res -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$ANDROID_JAR" \
  --manifest src/main/AndroidManifest.xml "$OUT/res.zip"
cd "$OUT/dex" && zip -q ../unsigned.apk classes.dex && cd ../..
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
if [ "${UNSIGNED:-0}" = "1" ]; then echo "Unsigned: $OUT/unsigned.apk"; ls -la "$OUT/unsigned.apk"; exit 0; fi
PASS=$(grep storePassword ../keystore.properties | cut -d= -f2)
APK="$OUT/tachiyomi-id.$SLUG-zulmeo-v$VERSION.apk"
"$BT/apksigner" sign --ks ../zulmeo-extensions.keystore --ks-key-alias zulmeo \
  --ks-pass "pass:$PASS" --key-pass "pass:$PASS" --out "$APK" "$OUT/aligned.apk"
"$BT/apksigner" verify "$APK" && ls -la "$APK"
