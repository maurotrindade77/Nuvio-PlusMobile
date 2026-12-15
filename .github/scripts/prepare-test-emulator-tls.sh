#!/usr/bin/env bash
# Test-only system trust in the disposable Actions AVD. Never change a physical device.
set -euo pipefail
[[ "$GITHUB_ACTIONS" == true && "$SIDE_BY_SIDE" == true ]]
# adbd can detach before returning the root acknowledgement.
for attempt in 1 2 3; do
    timeout 30 adb wait-for-device && adb root && break
    sleep 2
done
sleep 2
timeout 30 adb wait-for-device
[[ "$(adb get-serialno)" == emulator-* ]]
[[ "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 || "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
[[ "$(adb shell id -u | tr -d '\r')" == 0 ]]
ca=androidApp/build/generated/playback-fixture/res/raw/fixture_ca.pem
hash=$(openssl x509 -in "$ca" -subject_hash_old -noout)
adb push "$ca" "/data/local/tmp/$hash.0"
# API 36 uses Conscrypt's APEX. Keep the other roots, use a volatile overlay in
# the AVD's app process namespace, and discard everything with the emulator.
adb shell -T "hash=$hash sh -s" <<'AVD'
set -eu
store=/apex/com.android.conscrypt/cacerts
stage=/data/local/tmp/nuvio-certs
mkdir -p "$stage"
cp "$store"/* "$stage/"
cp "/data/local/tmp/${hash}.0" "$stage/"
chmod 755 "$stage"
chmod 644 "$stage"/*
chown -R root:root "$stage"
chcon -R u:object_r:system_file:s0 "$stage"
pids=$(pidof zygote64 zygote)
test -n "$pids"
for pid in $pids; do
    nsenter -t "$pid" -m -- mount -o bind "$stage" "$store"
    test -f "/proc/$pid/root$store/${hash}.0"
done
AVD
