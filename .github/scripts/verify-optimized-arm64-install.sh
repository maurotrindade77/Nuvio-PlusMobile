#!/usr/bin/env bash
set -euo pipefail

apk=$1
reference=$2
test_mode=${3:-update}
package=com.nuvio.plus.performance
launcher=com.nuvio.app.launcher.AppIconDefault

fail() {
    printf '::error title=ARM64 release blocked::%s\n' "$*"
    exit 1
}

[[ -f "$apk" && -f "$reference" ]] || fail 'The candidate or installed reference APK is missing.'
abis=$(adb shell getprop ro.product.cpu.abilist | tr -d '\r')
[[ ",$abis," == *,arm64-v8a,* ]] || fail 'The emulator cannot install an ARM64 APK.'
adb root
adb wait-for-device
[[ "$(adb shell id -u | tr -d '\r')" == 0 ]] || fail 'The emulator cannot write a private app-data fixture.'

launch() {
    local result
    result=$(adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER \
        -n "$package/$launcher")
    printf '%s\n' "$result"
    grep -q '^Status: ok' <<< "$result" || fail 'The launcher failed to open.'
    sleep 5
    adb shell pidof "$package" || fail 'The app process did not remain running.'
}

adb install --no-streaming "$reference"
launch
adb shell am force-stop "$package"

data="/data/user/0/$package"
marker="$data/files/.nuvio-replacement-fixture"
dns="$data/shared_prefs/app_network.xml"
uid=$(adb shell stat -c %u "$data" | tr -d '\r')
[[ "$uid" =~ ^[0-9]+$ && "$uid" -gt 0 ]] || fail 'The reference app data directory has no app owner.'
fixture=$(openssl rand -hex 16)
adb shell "mkdir -p '$data/files' '$data/shared_prefs'"
adb shell "chown $uid:$uid '$data/files' '$data/shared_prefs'"
printf '%s' "$fixture" | adb shell "cat > '$marker'"
printf '%s\n' '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>' \
    '<map><boolean name="cloudflare_doh" value="true" /></map>' | adb shell "cat > '$dns'"
adb shell "chown $uid:$uid '$marker' '$dns' && chmod 600 '$marker' '$dns' && restorecon -R '$data'"

apk_digest=$(sha256sum "$apk" | cut -d' ' -f1)
if [[ "$test_mode" == side ]]; then
    original=$package
    package=com.nuvio.plus.performance.teste166
    adb install --no-streaming "$apk"
    launch
    test_uid=$(adb shell stat -c %u "/data/user/0/$package" | tr -d '\r')
    [[ "$test_uid" =~ ^[0-9]+$ && "$test_uid" != "$uid" ]] || fail 'Shared UID'
    adb shell test ! -e "/data/user/0/$package/files/.nuvio-replacement-fixture" || fail 'Shared files'
    adb shell am force-stop "$package"
    package=$original
    launch
    [[ "$(adb shell cat "$marker" | tr -d '\r')" == "$fixture" ]] || fail 'Private marker changed'
    adb shell cat "$dns" | grep -Eq 'name="cloudflare_doh" value="true"' || fail 'DNS preference changed'
    adb shell am force-stop "$original"
    package=com.nuvio.plus.performance.teste166
    adb shell pm enable "$package/com.nuvio.app.features.player.PlaybackFixtureActivity"
    echo "::notice title=ARM64 coexistence::Both launchers opened with distinct UIDs ($uid / $test_uid). Original 6b862ff1 reopened with private marker and Cloudflare preference intact."
elif [[ "$test_mode" == internal ]]; then
    if result=$(adb install --no-streaming -r "$apk" 2>&1); then
        fail 'Android unexpectedly accepted the temporary signing key for an existing 6b862ff1 installation.'
    fi
    grep -Fq INSTALL_FAILED_UPDATE_INCOMPATIBLE <<< "$result" || fail "Unexpected adb result: $result"
    [[ "$(adb shell cat "$marker" | tr -d '\r')" == "$fixture" ]] || fail 'The failed replacement altered the private data fixture.'
    adb shell cat "$dns" | grep -Eq 'name="cloudflare_doh" value="true"' || fail 'The failed replacement altered the Cloudflare preference.'
    echo '::notice title=ARM64 replacement blocked::adb install -r over 6b862ff1 returned INSTALL_FAILED_UPDATE_INCOMPATIBLE. Private marker and Cloudflare preference unchanged after rejection.'
    adb uninstall "$package"
    adb install --no-streaming "$apk"
    launch
else
if ! result=$(adb install --no-streaming -r "$apk" 2>&1); then
    printf '%s\n' "$result"
    fail 'adb install -r failed over 6b862ff1.'
fi
grep -q '^Success' <<< "$result" || fail 'adb install -r did not report success.'
launch

[[ "$(adb shell cat "$marker" | tr -d '\r')" == "$fixture" ]] || fail 'The private data fixture was lost.'
adb shell cat "$dns" | grep -Eq 'name="cloudflare_doh" value="true"' || fail 'The Cloudflare DNS preference was lost.'
fi
installed_path=$(adb shell pm path "$package" | tr -d '\r')
[[ "$installed_path" == package:/*/base.apk ]] || fail 'The installed APK could not be located.'
verified=$(adb shell sha256sum "${installed_path#package:}" | cut -d' ' -f1)
[[ "$verified" == "$apk_digest" ]] || fail 'The installed APK does not match the candidate.'
if [[ "$test_mode" == side ]]; then
    echo "::notice title=ARM64 side by side::Installed test APK SHA-256: $verified"
elif [[ "$test_mode" == internal ]]; then
    echo "::notice title=ARM64 internal clean install::The current revision opened on Android 16. Installed APK SHA-256: $verified"
else
    echo "::notice title=ARM64 replacement 6b862ff1::adb install -r preserved the private marker and Cloudflare DNS preference after relaunch. Installed APK SHA-256: $verified"
fi
