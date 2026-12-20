#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"

if [ -n "${ANDROID_HOME:-}" ]; then
  SDK="$ANDROID_HOME"
elif [ -n "${ANDROID_SDK_ROOT:-}" ]; then
  SDK="$ANDROID_SDK_ROOT"
else
  SDK="${LOCALAPPDATA:-C:/Users/Administrator/AppData/Local}/Android/Sdk"
fi
SDK="${SDK//\\//}"
JAVA_HOME_DIR="${JAVA_HOME:-C:/Users/Administrator/tools/jdk-17.0.2}"
JAVA_HOME_DIR="${JAVA_HOME_DIR//\\//}"
BUILD_TOOLS_VERSION="${BUILD_TOOLS_VERSION:-36.0.0}"
BT="$SDK/build-tools/$BUILD_TOOLS_VERSION"
ANDROID_JAR="$SDK/platforms/android-19/android.jar"

JAVAC="$JAVA_HOME_DIR/bin/javac"
D8="$BT/d8.bat"
AAPT2="$BT/aapt2.exe"
APKSIGNER="$BT/apksigner.bat"

BUILD="$ROOT/build"
DIST="$ROOT/dist"
APK_NAME="localsend-receiver-legacy.apk"

rm -rf "$BUILD"
mkdir -p "$BUILD/classes" "$BUILD/dex" "$BUILD/gen" "$BUILD/libs" "$DIST"

# Extract Conscrypt classes.jar for compilation and dexing.
python -c "import zipfile; zipfile.ZipFile('libs/conscrypt-android-2.5.2.aar').extract('classes.jar', 'build/libs')"
mv build/libs/classes.jar build/libs/conscrypt-classes.jar

# Compile resources (layout + values).
"$AAPT2" compile --dir res -o "$BUILD/res.zip"

# Link resources and generate R.java.
"$AAPT2" link -o "$BUILD/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest AndroidManifest.xml \
  --min-sdk-version 19 \
  --target-sdk-version 19 \
  --java "$BUILD/gen" \
  "$BUILD/res.zip"

# Compile Java sources (application + generated R.java).
SOURCES=$(find src "$BUILD/gen" -name '*.java')
"$JAVAC" -source 8 -target 8 -Xlint:-options \
  -bootclasspath "$ANDROID_JAR" \
  -cp "libs/nanohttpd-2.3.1.jar;build/libs/conscrypt-classes.jar" \
  -d "$BUILD/classes" \
  $SOURCES

# Dex classes, NanoHTTPD and Conscrypt.
CLASS_FILES=$(find "$BUILD/classes" -name '*.class')
"$D8" --min-api 19 \
  --lib "$ANDROID_JAR" \
  --output "$BUILD/dex" \
  $CLASS_FILES \
  libs/nanohttpd-2.3.1.jar \
  build/libs/conscrypt-classes.jar

# Package assets and native library into the APK.
python package_apk.py

# Sign with the local debug keystore (v1 only for API 19).
"$APKSIGNER" sign \
  --ks probe.jks \
  --ks-pass pass:android \
  --key-pass pass:android \
  --v1-signing-enabled true \
  --v2-signing-enabled false \
  --v3-signing-enabled false \
  --v4-signing-enabled false \
  --out "$DIST/$APK_NAME" \
  "$BUILD/unsigned.apk"

echo "Built $DIST/$APK_NAME"
