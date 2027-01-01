#!/usr/bin/env bash
set -Eeuo pipefail

apk=$1
reference=$2
test_mode=${3:-update}
package=com.nuvio.plus.performance
launcher=com.nuvio.app.launcher.AppIconDefault

fail() {
    printf '::error title=ARM64 release blocked::%s\n' "$*"
    exit 1
}

trap 'fail "Installation check failed at line $LINENO for $package (exit $?)."' ERR

# A restarting adbd can close the connection before acknowledging "adb root".
# Retry only the emulator setup. Never replay an install or a launch.
wait_for_root() {
    local attempt
    for attempt in 1 2 3 4; do
        if timeout 30 adb wait-for-device; then
            if [[ "$(timeout 10 adb shell id -u | tr -d '\r')" == 0 ]]; then
                return 0
            fi
            if (( attempt < 4 )); then
                timeout 20 adb root || echo "Checking adbd after reconnect (attempt $attempt)"
            fi
        fi
        sleep 2
    done
    fail 'The emulator cannot write a private app-data fixture.'
}

[[ -f "$apk" && ( $test_mode == side || -f "$reference" ) ]] || fail 'The candidate or installed reference APK is missing.'
abis=$(adb shell getprop ro.product.cpu.abilist | tr -d '\r')
[[ ",$abis," == *,arm64-v8a,* ]] || fail 'The emulator cannot install an ARM64 APK.'
wait_for_root

launch() {
    local result
    result=$(adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER \
        -n "$package/$launcher")
    printf '%s\n' "$result"
    grep -q '^Status: ok' <<< "$result" || fail 'The launcher failed to open.'
    sleep 5
    adb shell pidof "$package" || fail 'The app process did not remain running.'
}

apk_digest=$(sha256sum "$apk" | cut -d' ' -f1)
if [[ "$test_mode" == side ]]; then
    : "${TRIAL_PACKAGE:?}"
    declare -A owners markers
    for apkref in "$reference" "$RUNNER_TEMP"/{beta7,beta8,beta9,beta10,beta11,beta12,beta13,beta14,beta15,beta16,beta17,beta18,beta19,beta20,beta21,beta22,beta23,beta24,beta25,beta26,beta27,beta28,beta29first,beta29,beta30,beta31,beta32}/*.apk; do
        [[ -f "$apkref" ]] || continue
        package=$("$ANDROID_HOME/build-tools/36.0.0/aapt" dump badging "$apkref" | sed -n "s/^package: name='\([^']*\)'.*/\1/p")
        adb install --no-streaming "$apkref"
        launch
        adb shell am force-stop "$package"
        data="/data/user/0/$package"
        uid=$(adb shell stat -c %u "$data" | tr -d '\r')
        [[ "$uid" =~ ^[1-9][0-9]+$ ]] || fail 'Missing UID'
        owners[$package]=$uid
        markers[$package]="$(openssl rand -hex 16) profile=fixture addon=local progress=247000 speed=1.25"
        marker="$data/files/.nuvio-replacement-fixture"
        dns="$data/shared_prefs/app_network.xml"
        adb shell "mkdir -p $data/files $data/shared_prefs && chown $uid:$uid $data/files $data/shared_prefs"
        printf '%s' "${markers[$package]}" | adb shell "cat > $marker"
        echo '<map><boolean name="cloudflare_doh" value="true" /></map>' | adb shell "cat > $dns"
        adb shell "chown $uid:$uid $marker $dns && chmod 600 $marker $dns && restorecon -R $data"
    done
    package=$TRIAL_PACKAGE
    if [[ -v owners[$package] ]]; then
        adb install --no-streaming -r "$apk"
    else
        adb install --no-streaming "$apk"
    fi
    launch
    test_uid=$(adb shell stat -c %u "/data/user/0/$package" | tr -d '\r')
    [[ "$test_uid" =~ ^[1-9][0-9]+$ ]] || fail 'Missing trial UID'
    if [[ ! -v owners[$package] ]]; then
        adb shell test ! -e "/data/user/0/$package/files/.nuvio-replacement-fixture" || fail 'Shared files'
    fi
    adb shell am force-stop "$package"
    for package in "${!owners[@]}"; do
        if [[ "$package" != "$TRIAL_PACKAGE" ]]; then
            [[ $test_uid != "${owners[$package]}" ]] || fail 'Shared UID'
        else
            [[ $test_uid == "${owners[$package]}" ]] || fail 'Upgrade changed UID'
        fi
        launch
        data="/data/user/0/$package"
        [[ "$(adb shell cat "$data/files/.nuvio-replacement-fixture" | tr -d '\r')" == "${markers[$package]}" ]] || fail 'Private marker changed'
        adb shell cat "$data/shared_prefs/app_network.xml" | grep -q 'name="cloudflare_doh" value="true"' || fail 'DNS preference changed'
        adb shell am force-stop "$package"
        echo "::notice title=Isolation::$package UID ${owners[$package]}, $TRIAL_PACKAGE UID $test_uid, private marker and DNS intact."
    done
    package=$TRIAL_PACKAGE
    adb shell pm enable "$package/com.nuvio.app.features.player.PlaybackFixtureActivity"
    echo "::notice title=Device::API $(adb shell getprop ro.build.version.sdk), ABI $abis, bridge $(adb shell getprop ro.dalvik.vm.native.bridge), pages $(adb shell getconf PAGE_SIZE)"
else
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

if [[ "$test_mode" == internal ]]; then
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
fi
installed_path=$(adb shell pm path "$package" | tr -d '\r')
[[ "$installed_path" == package:/*/base.apk ]] || fail 'The installed APK could not be located.'
verified=$(adb shell sha256sum "${installed_path#package:}" | cut -d' ' -f1)
[[ "$verified" == "$apk_digest" ]] || fail 'The installed APK does not match the candidate.'
if [[ "$test_mode" == side ]]; then
    if [[ ${VERIFY_REPEAT:-false} == true ]]; then
        echo "Repeated install verified $verified"
    else
        echo "::notice title=ARM64 side by side::Installed test APK SHA-256: $verified"
    fi
elif [[ "$test_mode" == internal ]]; then
    echo "::notice title=ARM64 internal clean install::The current revision opened on Android 16. Installed APK SHA-256: $verified"
else
    echo "::notice title=ARM64 replacement 6b862ff1::adb install -r preserved the private marker and Cloudflare DNS preference after relaunch. Installed APK SHA-256: $verified"
fi
