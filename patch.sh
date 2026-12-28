#!/usr/bin/env bash
# Patch a Google Maps APK for the car: a layout for the instrument cluster (ClusterLayout), Google sign-in through
# microG, and an update check against this repository's releases. Takes a single universal APK (APKMirror's
# "nodpi" APK, or tools/apkmirror.py's output). Runs in Git Bash on Windows and in bash on Linux (CI).
#
# Usage:  bash patch.sh <input.apk> [output.apk]
#   MICROG_SIGNATURE  the SHA-1 (40 hex) of Maps' signing certificate: Google sign-in and the other Play services
#            go to microG (app.revanced.android.gms, ReVanced/Morphe GmsCore), which presents Maps' package name and
#            this signature to Google (tools/microg.py). Default: the certificate of <input.apk>;
#            MICROG_SIGNATURE= builds for Google Play services.
# Tools: ANDROID_HOME (else %LOCALAPPDATA%/Android/Sdk), JAVA_HOME (JDK 17+), APKTOOL (apktool 3.x jar).
# Signing: KEYSTORE, KS_PASS, KS_ALIAS, KEY_PASS; unset ones come from signing.properties next to this script
# (gitignored: storeFile, storePassword, keyAlias, keyPassword), else maps-patch.keystore (created on first run).
# BUILD_NUMBER: this build's number (CI: the commit count of main); the APK's versionName becomes
#   "<Maps version>-build<N>" and the app offers releases with a higher number. Unset/0: "<Maps version>-dev",
#   no update check.
# DEX_ONLY=1: reuse the last rebuild of Maps' own dex (work/) and only recompile src/: minutes saved while
#   working on the Java side.
# Output: <output.apk> (default: <input>-cluster.apk next to the input).
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
SDK="${ANDROID_HOME:-${LOCALAPPDATA:-}/Android/Sdk}"
BT="${BUILD_TOOLS:-$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)}"
ANDROID_JAR="${ANDROID_JAR:-$(ls -d "$SDK"/platforms/android-*/android.jar | sort -V | tail -1)}"
APKTOOL="${APKTOOL:-/c/repos/jconfig-rea2/tools/apktool_3.0.3.jar}"
prop() { [ -f "$HERE/signing.properties" ] && sed -n "s/^$1=//p" "$HERE/signing.properties" | tr -d '\r' || true; }
SF=$(prop storeFile)
KEYSTORE="${KEYSTORE:-${SF:+$HERE/$SF}}"; KEYSTORE="${KEYSTORE:-$HERE/maps-patch.keystore}"
KS_PASS="${KS_PASS:-$(prop storePassword)}"; KS_PASS="${KS_PASS:-mapspatch}"
KS_ALIAS="${KS_ALIAS:-$(prop keyAlias)}"; KS_ALIAS="${KS_ALIAS:-mapspatch}"
KEY_PASS="${KEY_PASS:-$(prop keyPassword)}"; KEY_PASS="${KEY_PASS:-$KS_PASS}"
PY="${PYTHON:-python}"
JAVA_OPTS_BIG="-Xmx6g"

for jdk in "/c/Program Files/Microsoft/jdk-21.0.6.7-hotspot" "/c/Program Files/Microsoft/jdk-17.0.14.7-hotspot"; do
  if [ -z "${JAVA_HOME:-}" ] && [ -d "$jdk" ]; then export JAVA_HOME="$jdk"; fi
done
if [ -n "${JAVA_HOME:-}" ]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
if [ -f "$BT/aapt2.exe" ]; then EXE=.exe; BAT=.bat; else EXE=; BAT=; fi
w() { if command -v cygpath >/dev/null; then cygpath -w "$1"; else echo "$1"; fi; }

IN=$(cd "$(dirname "$1")" && pwd)/$(basename "$1")
OUT="${2:-${IN%.apk}-cluster.apk}"
WORK="$HERE/work/$(basename "${IN%.apk}")"
test -f "$IN" || { echo "no such apk: $IN"; exit 1; }
test -f "$APKTOOL" || { echo "apktool jar not found: $APKTOOL (set APKTOOL)"; exit 1; }
mkdir -p "$WORK" "$HERE/gen"
# the SHA-1 of the certificate Maps is signed with, read from the input
export MICROG_SIGNATURE="${MICROG_SIGNATURE-$("$PY" -I "$HERE/tools/signature.py" --sha1 "$(w "$IN")")}"

echo "== 1. self-check the pure rules"
rm -rf "$WORK/test" "$WORK/classes" "$WORK/dex"; mkdir -p "$WORK/test" "$WORK/classes" "$WORK/dex"
javac --release 8 -encoding UTF-8 -d "$(w "$WORK/test")" "$(w "$HERE/src/com/carlosrpg/mapscluster/UpdateTag.java")" \
  "$(w "$HERE/test/UpdateTagCheck.java")"
java -cp "$(w "$WORK/test")" com.carlosrpg.mapscluster.UpdateTagCheck

MAPS_VERSION=$("$BT/aapt2$EXE" dump badging "$(w "$IN")" 2>/dev/null | sed -nE "s/^package:.* versionName='([^']+)'.*/\1/p")
test -n "$MAPS_VERSION" || { echo "could not read versionName"; exit 1; }
BUILD=$((${BUILD_NUMBER:-0}))
if [ "$BUILD" -gt 0 ]; then export VERSION_NAME="$MAPS_VERSION-build$BUILD"; else export VERSION_NAME="$MAPS_VERSION-dev"; fi
echo "   version: $VERSION_NAME"

if [ -n "${DEX_ONLY:-}" ] && [ -f "$WORK/apktool.apk" ]; then
  echo "== 2-4. reusing the last rebuild of Maps' dex (DEX_ONLY)"
else
  echo "== 2. decode the apk"
  java $JAVA_OPTS_BIG -jar "$(w "$APKTOOL")" d -r -f -o "$(w "$WORK/base")" "$(w "$IN")"

  echo "== 2a. keep presenting the original signing certificate"
  PKG=$("$BT/aapt2$EXE" dump badging "$(w "$IN")" 2>/dev/null | sed -nE "s/^package: name='([^']+)'.*/\\1/p")
  "$PY" -I "$HERE/tools/signature.py" "$(w "$IN")" "$(w "$WORK/base")" "$(w "$HERE/gen/OriginalCert.java")" "$PKG"

  echo "== 2c. the car's place on the cluster map"
  "$PY" -I "$HERE/tools/camera.py" "$(w "$WORK/base")"

  echo "== 2d. the cluster window class (QuickSettings opens it on the instrument cluster)"
  "$PY" -I "$HERE/tools/cluster_activity.py" "$(w "$WORK/base")"

  echo "== 2e. the size on the centre display"
  "$PY" -I "$HERE/tools/ui_scale.py" "$(w "$WORK/base")"

  echo "== 2f. the colours of a route follow Maps' theme"
  "$PY" -I "$HERE/tools/nav_theme.py" "$(w "$WORK/base")"

  if [ -n "$MICROG_SIGNATURE" ]; then
    echo "== 2b. microG instead of Google Play services"
    "$PY" -I "$HERE/tools/microg.py" "$(w "$WORK/base")"
  fi

  echo "== 3. hook the Application's onCreate (first instruction)"
  APP_CLASS=$("$BT/aapt2$EXE" dump xmltree --file AndroidManifest.xml "$(w "$IN")" 2>/dev/null \
    | awk '/E: application/{a=1} a && /A: http:\/\/schemas.android.com\/apk\/res\/android:name/{print; exit}' \
    | grep -oE '"[^"]+"' | head -1 | tr -d '"')
  test -n "$APP_CLASS" || { echo "could not read application android:name"; exit 1; }
  echo "   application: $APP_CLASS"
  "$PY" -I "$HERE/tools/hook_oncreate.py" "$(w "$WORK/base")" "$APP_CLASS"

  echo "== 4. rebuild Maps' dex"
  rm -f "$WORK/apktool.apk"
  java $JAVA_OPTS_BIG -jar "$(w "$APKTOOL")" b -f -o "$(w "$WORK/apktool.apk")" "$(w "$WORK/base")"
fi

echo "== 5. compile the patch classes (they compile against android.jar only) and dex them"
# BUILD: the number a release is tagged with; 0 (a local build) never asks for updates.
echo "package com.carlosrpg.mapscluster; final class BuildInfo { static final int BUILD = $BUILD; }" > "$HERE/gen/BuildInfo.java"
SRC=(); for f in "$HERE"/src/com/carlosrpg/mapscluster/*.java "$HERE"/gen/*.java; do SRC+=("$(w "$f")"); done
javac --release 8 -encoding UTF-8 -nowarn -cp "$(w "$ANDROID_JAR")" -d "$(w "$WORK/classes")" "${SRC[@]}"
CLS=(); while IFS= read -r c; do CLS+=("$(w "$c")"); done < <(find "$WORK/classes" -name '*.class')
MIN=$("$BT/aapt2$EXE" dump badging "$(w "$IN")" 2>/dev/null | sed -nE "s/.*sdkVersion:'([0-9]+)'.*/\1/p" | head -1)
"$BT/d8$BAT" --release --min-api "${MIN:-29}" --lib "$(w "$ANDROID_JAR")" --output "$(w "$WORK/dex")" "${CLS[@]}"

echo "== 6. assemble (resources/libs/manifest from the original, dex from the rebuild + the patch classes)"
rm -f "$WORK/unsigned.apk" "$WORK/aligned.apk"
"$PY" -I "$HERE/tools/assemble.py" "$(w "$IN")" "$(w "$WORK/apktool.apk")" "$(w "$WORK/dex/classes.dex")" "$(w "$WORK/unsigned.apk")"
"$BT/zipalign$EXE" -P 16 -f 4 "$(w "$WORK/unsigned.apk")" "$(w "$WORK/aligned.apk")"

echo "== 7. sign"
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -keystore "$(w "$KEYSTORE")" -storepass "$KS_PASS" -keypass "$KS_PASS" -alias "$KS_ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Maps cluster patch (personal sideload)"
fi
"$BT/apksigner$BAT" sign --ks "$(w "$KEYSTORE")" --ks-pass "pass:$KS_PASS" --ks-key-alias "$KS_ALIAS" --key-pass "pass:$KEY_PASS" \
  --in "$(w "$WORK/aligned.apk")" --out "$(w "$OUT")"
rm -f "$OUT.idsig" "$WORK/unsigned.apk" "$WORK/aligned.apk"

echo "== 8. verify"
"$BT/apksigner$BAT" verify "$(w "$OUT")" >/dev/null && echo "signature ok"
"$PY" -I "$HERE/tools/verify.py" "$(w "$OUT")" "$(w "$IN")"
"$BT/aapt2$EXE" dump permissions "$(w "$OUT")" | grep -q "REQUEST_INSTALL_PACKAGES" \
  || { echo "FAIL the install permission is not in the manifest"; exit 1; }
"$BT/aapt2$EXE" dump badging "$(w "$OUT")" 2>/dev/null | grep -q "versionName='$VERSION_NAME'" || { echo "FAIL versionName is not $VERSION_NAME"; exit 1; }
echo "version $VERSION_NAME"
echo "Done: $OUT"
