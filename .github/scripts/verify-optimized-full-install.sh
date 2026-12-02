#!/usr/bin/env bash
set -euo pipefail

apk=$1
package=com.nuvio.plus.performance
launcher=com.nuvio.app.launcher.AppIconDefault

if ! installed=$(adb install --no-streaming "$apk" 2>&1); then
    printf '%s\n' "$installed"
    printf '::error title=Optimized APK installation::%s\n' "$(tail -n 1 <<< "$installed" | tr -d '\r')"
    exit 1
fi
printf '%s\n' "$installed"
echo '::notice title=Optimized APK installation::Android accepted the APK.'

launch=$(adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER \
    -n "$package/$launcher" 2>&1) || true
printf '%s\n' "$launch"
sleep 5
if ! grep -q '^Status: ok' <<< "$launch" || ! adb shell pidof "$package"; then
    logs=$(adb logcat -d -t 1500 'AndroidRuntime:E' '*:S') || true
    printf '%s\n' "$logs"
    reason=$(awk '/Caused by:|FATAL EXCEPTION|Unable to start activity/ {line=$0} END {print line}' <<< "$logs")
    if [[ -z "$reason" ]]; then
        reason=$(sed -n '/^Error\|^Status:/p' <<< "$launch" | tail -n 1 | tr -d '\r')
    fi
    printf '::error title=Optimized APK launch::%s\n' "${reason:-Android did not leave the launcher process running.}"
    exit 1
fi

echo '::notice title=Optimized Full launch::The launcher started and the process stayed running on Android 16 x86_64.'
