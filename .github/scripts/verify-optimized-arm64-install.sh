#!/usr/bin/env bash
set -euo pipefail

build_dir=$1
apk="$build_dir/nuvio-mobile-full-optimized-arm64.apk"
universal="$build_dir/validated-universal/nuvio-mobile-full-optimized.apk"
previous="$build_dir/previous-optimized/nuvio-mobile-full-optimized.apk"
script_dir=$(cd "$(dirname "$0")" && pwd)

bash "$script_dir/verify-optimized-full-install.sh" "$universal"
abis=$(adb shell getprop ro.product.cpu.abilist | tr -d '\r')
if [[ ",$abis," != *,arm64-v8a,* ]]; then
    echo "::notice title=ARM64 emulator coverage::This Android 16 x86_64 image supports $abis. ARM64 installation and launch require a compatible device."
    exit 0
fi

adb uninstall com.nuvio.plus.performance
bash "$script_dir/verify-optimized-full-install.sh" "$apk" "$previous"
echo '::notice title=ARM64 emulator coverage::The ARM64-only APK installed and launched on the Android 16 x86_64 image via ARM64 ABI translation.'
