#!/usr/bin/env bash
# Build FM-1 Station without Gradle: clang (NDK) -> aapt2 -> javac -> d8 -> zipalign -> apksigner.
set -euo pipefail
cd "$(dirname "$0")"
BT=$HOME/Android/Sdk/build-tools/34.0.0
JAR=$HOME/Android/Sdk/platforms/android-34/android.jar
CLANG=${NDK_CLANG:-$HOME/Android/ndk-extract/android-ndk-r28c/toolchains/llvm/prebuilt/linux-x86_64/bin/clang}
OUT=build; mkdir -p $OUT/res $OUT/gen $OUT/classes $OUT/dex $OUT/lib/arm64-v8a
find $OUT/classes $OUT/dex $OUT/res $OUT/gen -type f -delete
$CLANG --target=aarch64-linux-android29 -shared -fPIC -O2 -Wall -Wl,-z,max-page-size=16384 \
  -o $OUT/lib/arm64-v8a/libusbiso.so jni/usbiso.c
$BT/aapt2 compile --dir res -o $OUT/res/
$BT/aapt2 link -I $JAR --manifest AndroidManifest.xml $OUT/res/*.flat --java $OUT/gen -o $OUT/unsigned.apk
javac -source 8 -target 8 -Xlint:-options -classpath $JAR -d $OUT/classes $(find src $OUT/gen -name '*.java')
$BT/d8 --min-api 29 --lib $JAR --output $OUT/dex $(find $OUT/classes -name '*.class')
cp $OUT/unsigned.apk $OUT/with-dex.apk
(cd $OUT/dex && zip -q ../with-dex.apk classes.dex)
(cd $OUT && zip -q with-dex.apk lib/arm64-v8a/libusbiso.so)
$BT/zipalign -f -p 16 $OUT/with-dex.apk $OUT/aligned.apk
# Signing key and its password live outside the repo (FM1_KEYSTORE / FM1_KEYPASS_FILE).
KS=${FM1_KEYSTORE:-$HOME/.config/claude-secrets/android/fm1-station.keystore}
PASSF=${FM1_KEYPASS_FILE:-$HOME/.config/claude-secrets/android/fm1-station.pass}
[ -f "$KS" ] && [ -f "$PASSF" ] || { echo "signing key not found: set FM1_KEYSTORE and FM1_KEYPASS_FILE" >&2; exit 1; }
NAME=$(grep -o 'versionName="[^"]*"' AndroidManifest.xml | cut -d'"' -f2)
APK="$OUT/FM-1-Station-$NAME.apk"
rm -f $OUT/FM-1-Station-*.apk
$BT/apksigner sign --ks "$KS" --ks-pass file:"$PASSF" --out "$APK" $OUT/aligned.apk
$BT/apksigner verify "$APK" && ls -l "$APK"
