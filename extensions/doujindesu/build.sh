#!/usr/bin/env bash
# Manual extension build (no Gradle): kotlinc + d8 + aapt2 + apksigner.
# Stubs are compile-only and excluded from the APK.
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/jdk21}"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="${ANDROID_SDK:-$HOME/workspace/tools/android-sdk}"
BT="$SDK/build-tools/35.0.0"
ANDROID_JAR="$SDK/platforms/android-37.0/android.jar"
[ -f "$ANDROID_JAR" ] || ANDROID_JAR="$SDK/platforms/android-34/android.jar"
TOOLS="${EXT_TOOLS:-$HOME/workspace/zulmanga/extensions/tools}"
OUT=build
rm -rf "$OUT" && mkdir -p "$OUT/classes" "$OUT/dex"
# Icon PNG is stored base64 in the repo (connector cannot push binaries).
if [ ! -f src/main/res/mipmap-xxxhdpi/ic_launcher.png ] && [ -f icon/ic_launcher.png.b64 ]; then
  mkdir -p src/main/res/mipmap-xxxhdpi
  base64 -d icon/ic_launcher.png.b64 > src/main/res/mipmap-xxxhdpi/ic_launcher.png
fi

"$TOOLS/kotlinc/bin/kotlinc" \
  -cp "$ANDROID_JAR:$TOOLS/okhttp.jar:$TOOLS/okio.jar" \
  -d "$OUT/classes" \
  stubs/Stubs.kt stubs/HttpSourceStub.kt \
  src/main/kotlin/id/zulmeo/extension/doujindesu/Doujindesu.kt

# Drop compile-only stub classes; Mihon provides them at runtime.
rm -rf "$OUT/classes/eu"

# Host-provided libs (OkHttp, Okio, Kotlin stdlib, RxJava, Jsoup,
# Injekt, coroutines) are compileOnly: Mihon supplies them at runtime.
# Packaging our own copies causes VerifyError (duplicate class identity
# across classloaders), e.g. okhttp3.Headers$Builder not instance of
# itself. Only our own classes go into the dex.
"$BT/d8" --lib "$ANDROID_JAR" --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class')

"$BT/aapt2" compile --dir src/main/res -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/unsigned.apk" \
  -I "$ANDROID_JAR" \
  --manifest src/main/AndroidManifest.xml \
  "$OUT/res.zip"

cd "$OUT/dex" && zip -q ../unsigned.apk classes.dex && cd ../..
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

if [ "${UNSIGNED:-0}" = "1" ]; then
  echo "Unsigned build: $OUT/unsigned.apk"
  ls -la "$OUT/unsigned.apk"
  exit 0
fi
PASS=$(grep storePassword ../keystore.properties | cut -d= -f2)
"$BT/apksigner" sign \
  --ks ../zulmeo-extensions.keystore --ks-key-alias zulmeo \
  --ks-pass "pass:$PASS" --key-pass "pass:$PASS" \
  --out "$OUT/tachiyomi-id.doujindesu-zulmeo-v1.6.9.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify --verbose "$OUT/tachiyomi-id.doujindesu-zulmeo-v1.6.9.apk" | head -5
ls -la "$OUT"/*.apk
