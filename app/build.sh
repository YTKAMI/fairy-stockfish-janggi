#!/bin/bash
# Build the APK without Gradle: aapt2 -> javac -> d8 -> zip -> zipalign -> apksigner
#
# Requirements
#   JAVA_HOME with javac 11+, Android SDK (platform 35, build-tools 35.0.0), zip, unzip
#   lib/arm64-v8a/libfsk.so, libfskdot.so (engine) and libgen.so (generator) already built
#   — see BUILD-NOTES-KO.txt for the NDK commands that produce them.
#
# Signing (optional)
#   JANGGI_KEYSTORE=/path/to/key.jks JANGGI_KEYSTORE_PASSWORD=... [JANGGI_KEY_PASSWORD=...] ./build.sh
#   Without those variables the script produces an unsigned, zip-aligned APK you can sign yourself.
#   No keystore or password is kept in this repository.
set -e
cd "$(dirname "$0")"

SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}
BT=${BUILD_TOOLS:-$SDK/build-tools/35.0.0}
JAR=$SDK/platforms/android-35/android.jar
OUT=build
rm -rf "$OUT"; mkdir -p "$OUT"/res "$OUT"/gen "$OUT"/classes "$OUT"/dex

"$BT"/aapt2 compile --dir res -o "$OUT"/res/res.zip
"$BT"/aapt2 link -o "$OUT"/base.apk -I "$JAR" --manifest AndroidManifest.xml \
  --java "$OUT"/gen --min-sdk-version 29 --target-sdk-version 34 \
  --version-code 6 --version-name 1.5 \
  -0 nnue "$OUT"/res/res.zip
javac --release 11 -encoding UTF-8 -nowarn -cp "$JAR" -d "$OUT"/classes $(find src "$OUT"/gen -name '*.java')
"$BT"/d8 --release --min-api 29 --lib "$JAR" --output "$OUT"/dex $(find "$OUT"/classes -name '*.class')
cp "$OUT"/base.apk "$OUT"/unsigned.apk
(cd "$OUT"/dex && zip -q -X ../unsigned.apk classes.dex)
# Native libraries are stored compressed and unpacked at install time (extractNativeLibs=true).
if [ ! -d lib ]; then
  echo "lib/ is missing: put libfsk.so, libfskdot.so and libgen.so in lib/arm64-v8a/ first" >&2
  exit 1
fi
zip -q -X -r "$OUT"/unsigned.apk lib
"$BT"/zipalign -f -p 4 "$OUT"/unsigned.apk "$OUT"/aligned.apk

if [ -n "$JANGGI_KEYSTORE" ] && [ -f "$JANGGI_KEYSTORE" ]; then
  if [ -n "$JANGGI_KEY_PASSWORD" ]; then
    "$BT"/apksigner sign --ks "$JANGGI_KEYSTORE" \
      --ks-pass env:JANGGI_KEYSTORE_PASSWORD --key-pass env:JANGGI_KEY_PASSWORD \
      --out "$OUT"/janggi_factory.apk "$OUT"/aligned.apk
  else
    "$BT"/apksigner sign --ks "$JANGGI_KEYSTORE" \
      --ks-pass env:JANGGI_KEYSTORE_PASSWORD \
      --out "$OUT"/janggi_factory.apk "$OUT"/aligned.apk
  fi
  "$BT"/apksigner verify "$OUT"/janggi_factory.apk
  echo "signed: $OUT/janggi_factory.apk"
else
  cp "$OUT"/aligned.apk "$OUT"/janggi_factory-unsigned.apk
  echo "unsigned: $OUT/janggi_factory-unsigned.apk (set JANGGI_KEYSTORE and JANGGI_KEYSTORE_PASSWORD to sign)"
fi
ls -la "$OUT"/*.apk
