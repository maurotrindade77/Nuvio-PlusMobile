#!/usr/bin/env bash
set -euo pipefail

apk=$1
package=com.nuvio.plus.performance
launcher=com.nuvio.app.launcher.AppIconDefault

reference=${2:-}
installed=""
if [[ -n "$reference" && -f "$reference" ]]; then
    adb install --no-streaming "$reference"
    if installed=$(adb install --no-streaming -r "$apk" 2>&1); then
        echo '::notice title=Optimized APK replacement::Android accepted an in-place installation over the reference APK.'
    else
        if ! grep -Fq 'INSTALL_FAILED_UPDATE_INCOMPATIBLE' <<< "$installed"; then
            printf '%s\n' "$installed"
            exit 1
        fi
        echo '::notice title=Optimized APK replacement::Android rejected the in-place install over the reference APK with INSTALL_FAILED_UPDATE_INCOMPATIBLE.'
        adb uninstall "$package"
        installed=""
    fi
fi
if [[ -z "$installed" ]] && ! installed=$(adb install --no-streaming "$apk" 2>&1); then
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
