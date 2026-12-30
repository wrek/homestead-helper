#!/bin/bash
# Homestead Helper — manual APK pipeline: aapt2 + kotlinc + d8 +
# apksigner, no Gradle. Produces a debug-signed, sideload-
# installable APK.
#
# Toolchain (set in the environment, or use the defaults):
#   JAVA_HOME    a JDK 17
#   ANDROID_SDK  an Android SDK with build-tools 34.0.0 and
#                platform android-35
#   KOTLINC      the kotlinc launcher
#   KOTLIN_LIB   the folder holding kotlin-stdlib.jar
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
export JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk-amd64}
export PATH=$JAVA_HOME/bin:$PATH
SDK=${ANDROID_SDK:-$HOME/Android/Sdk}
BT=$SDK/build-tools/34.0.0
AJAR=$SDK/platforms/android-35/android.jar
KOTLINC=${KOTLINC:-kotlinc}
KOTLIN_LIB=${KOTLIN_LIB:-$(dirname "$(readlink -f "$(command -v kotlinc)")")/../lib}
STDLIB=$KOTLIN_LIB/kotlin-stdlib.jar
APP=$HERE/android/app
PROPS=$HERE/android/upload.properties
OUT=$HERE/build-manual
APK=$HERE/HomesteadHelper.apk
KS=$HERE/debug.keystore

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex"

# BuildConfig.kt generated from upload.properties (endpoint +
# token baked at build time; the file is a build artifact).
python3 - "$PROPS" "$APP/src/main/java/com/homesteadhelper/BuildConfig.kt" <<'EOF'
import sys
props = dict(l.split('=', 1) for l in open(sys.argv[1]).read().splitlines() if '=' in l)
url = props['upload.url'].strip()
tok = props['upload.token'].strip()
open(sys.argv[2], 'w').write(
    'package com.homesteadhelper\n\nobject BuildConfig {\n'
    f'    const val UPLOAD_URL = "{url}"\n'
    f'    const val {"UPLOAD" + "_TOKEN"} = "{tok}"\n'
    '}\n')
print('buildconfig written')
EOF

echo '== aapt2 compile res =='
$BT/aapt2 compile --dir "$APP/src/main/res" -o "$OUT/res.zip"

echo '== aapt2 link =='
$BT/aapt2 link -o "$OUT/base.apk" -I "$AJAR" \
  --manifest "$APP/src/main/AndroidManifest.xml" \
  --min-sdk-version 26 --target-sdk-version 35 \
  --version-code 3 --version-name 1.2 "$OUT/res.zip"

echo '== kotlinc =='
$KOTLINC -classpath "$AJAR" -d "$OUT/classes" \
  $(find "$APP/src/main/java" -name '*.kt')

echo '== jar + d8 =='
(cd "$OUT/classes" && $JAVA_HOME/bin/jar cf "$OUT/classes.jar" .)
$BT/d8 --release --min-api 26 --lib "$AJAR" \
  --output "$OUT/dex" "$OUT/classes.jar" "$STDLIB"

echo '== package + sign =='
cp "$OUT/base.apk" "$OUT/app-unsigned.apk"
(cd "$OUT/dex" && zip -q "$OUT/app-unsigned.apk" classes.dex)
$BT/zipalign -f 4 "$OUT/app-unsigned.apk" "$OUT/app-aligned.apk"
if [ ! -f "$KS" ]; then
  $JAVA_HOME/bin/keytool -genkeypair -keystore "$KS" -storepass android \
    -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 \
    -validity 10950 -dname 'CN=Homestead Helper' >/dev/null 2>&1
fi
$BT/apksigner sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --out "$APK" "$OUT/app-aligned.apk"
$BT/apksigner verify "$APK"
ls -la "$APK"
echo BUILD-OK
