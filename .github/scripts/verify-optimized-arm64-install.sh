#!/usr/bin/env bash
set -euo pipefail

build_dir=$1
apk="$build_dir/nuvio-mobile-full-optimized-arm64.apk"
universal="$build_dir/validated-universal/nuvio-mobile-full-optimized.apk"
previous="$build_dir/previous-optimized/nuvio-mobile-full-optimized.apk"
previous_arm64="$build_dir/previous-arm64/nuvio-mobile-full-optimized-arm64.apk"
script_dir=$(cd "$(dirname "$0")" && pwd)
package=com.nuvio.plus.performance

bash "$script_dir/verify-optimized-full-install.sh" "$universal"
abis=$(adb shell getprop ro.product.cpu.abilist | tr -d '\r')
if [[ ",$abis," != *,arm64-v8a,* ]]; then
    echo "::notice title=ARM64 emulator coverage::This Android 16 x86_64 image supports $abis. ARM64 installation and launch require a compatible device."
    exit 0
fi

adb uninstall "$package"
adb root || true
adb wait-for-device
root_uid=$(adb shell id -u | tr -d '\r')
marker="/data/user/0/$package/files/.nuvio-replacement-fixture"

check_replacement() {
    local revision=$1 reference=$2 result
    if [[ ! -f "$reference" ]]; then
        echo "::warning title=ARM64 replacement $revision::The reference APK was unavailable."
        return
    fi
    adb install --no-streaming "$reference"
    if [[ "$root_uid" == 0 ]]; then
        adb shell "mkdir -p ${marker%/*} && printf retained > $marker"
    fi
    if result=$(adb install --no-streaming -r "$apk" 2>&1); then
        if [[ "$root_uid" == 0 ]]; then
            [[ "$(adb shell cat "$marker" | tr -d '\r')" == retained ]]
            echo "::notice title=ARM64 replacement $revision::Android accepted the in-place update and preserved the private data fixture."
        else
            echo "::notice title=ARM64 replacement $revision::Android accepted the in-place update. The emulator could not check a private data fixture."
        fi
    elif grep -Fq 'INSTALL_FAILED_UPDATE_INCOMPATIBLE' <<< "$result"; then
        echo "::notice title=ARM64 replacement $revision::Android rejected the in-place update with INSTALL_FAILED_UPDATE_INCOMPATIBLE."
    else
        printf '%s\n' "$result"
        exit 1
    fi
    adb uninstall "$package"
}

check_replacement 1ae4efcc "$previous"
check_replacement 29afd2fe "$previous_arm64"
bash "$script_dir/verify-optimized-full-install.sh" "$apk"
echo '::notice title=ARM64 emulator coverage::The ARM64-only APK installed and launched on the Android 16 x86_64 image via ARM64 ABI translation.'
