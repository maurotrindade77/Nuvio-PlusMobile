#!/usr/bin/env bash
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true ]]
src=$(realpath "$(dirname "$0")")
sdk="$ANDROID_HOME/platforms/android-36/android.jar"
tools="$ANDROID_HOME/build-tools/36.0.0"
[[ -f "$sdk" && -x "$tools/d8" ]] || sdkmanager 'platforms;android-36' 'build-tools;36.0.0'
cd "$RUNNER_TEMP"
mkdir -p classes
javac --release 11 -classpath "$sdk" -d classes "$src/Probe.java"
"$tools/d8" --lib "$sdk" --min-api 29 --output . classes/com/nuvio/ci/marker/Probe*.class
"$tools/aapt2" link -o unsigned.apk -I "$sdk" --manifest "$src/AndroidManifest.xml"
zip -q unsigned.apk classes.dex
password=$(openssl rand -hex 20)
keytool -genkeypair -alias avd -keystore local.p12 -storepass "$password" -keyalg RSA -dname "CN=Local AVD" -validity 1 >/dev/null
"$tools/apksigner" sign --ks local.p12 --ks-pass pass:"$password" --out probe.apk unsigned.apk
rm local.p12
