#!/usr/bin/env bash
set -euo pipefail

apk=$1
reported_apk=$2
package=com.nuviodebug.com
reported_sha256=fab21c8652625ff949c1fccb3938ac4ff01b7d2c2836cd24f4d242add19e852a

trap 'echo "::error title=FullDebug installation::Command failed at line $LINENO: $BASH_COMMAND"' ERR

if adb shell pm path "$package" | grep -q '^package:'; then
    echo 'Expected a clean emulator without Nuvio Debug installed' >&2
    exit 1
fi

if [[ "${BENCHMARK_ANDROID_NAVIGATION:-false}" == true ]]; then
    echo 'Comparison APK will be used for the navigation benchmark.'
elif [[ ! -f "$reported_apk" ]]; then
    echo '::warning title=Previous APK::The reported artifact was unavailable for comparison.'
elif ! printf '%s  %s\n' "$reported_sha256" "$reported_apk" | sha256sum --check; then
    echo '::warning title=Previous APK::The downloaded APK did not match the original SHA-256.'
elif reported_install=$(adb install --no-streaming "$reported_apk" 2>&1); then
    printf '%s\n' "$reported_install"
    echo '::notice title=Previous APK::The original artifact passed a clean install on the Android 16 emulator.'
    adb uninstall "$package"
else
    printf '%s\n' "$reported_install"
    printf '::warning title=Previous APK::%s\n' "$(printf '%s\n' "$reported_install" | tail -n 1 | tr -d '\r')"
fi

adb install --no-streaming "$apk"
adb shell pm path "$package" | grep '^package:'

launch=$(adb shell am start -W -n "$package/com.nuvio.app.MainActivity" | tr -d '\r')
printf '%s\n' "$launch"
grep -qx 'Status: ok' <<< "$launch"
sleep 3
if ! adb shell pidof "$package"; then
    adb logcat -d -t 1000 'AndroidRuntime:E' '*:S'
    exit 1
fi

echo '::notice title=FullDebug installation::Android 16 accepted a clean install and launched Nuvio Debug.'

if [[ "${BENCHMARK_ANDROID_NAVIGATION:-false}" == true ]]; then
    adb uninstall "$package"
    for setting in window_animation_scale transition_animation_scale animator_duration_scale; do
        adb shell settings put global "$setting" 1
    done
    if ! python3 .github/scripts/measure-navigation.py "$reported_apk" "$apk"; then
        echo 'The navigation comparison did not finish. See the benchmark annotation for details.'
    fi
fi
