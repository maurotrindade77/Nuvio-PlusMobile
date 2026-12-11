#!/usr/bin/env bash
set -euo pipefail

adb install --no-streaming androidApp/build/outputs/apk/full/debug/androidApp-full-debug.apk
adb install -t --no-streaming androidApp/build/outputs/apk/androidTest/full/debug/androidApp-full-debug-androidTest.apk
runner=$(adb shell pm list instrumentation com.nuviodebug.com | sed -n 's/^instrumentation:\([^ ]*\).*$/\1/p' | tr -d '\r')
test -n "$runner"
classes=com.nuvio.android.SubtitlePlaybackTest,com.nuvio.android.MpvSurfaceTest
adb shell am instrument -w -r -e class "$classes" "$runner" > "$RUNNER_TEMP/playback-tests.log"
cat "$RUNNER_TEMP/playback-tests.log"
if grep -q 'OK (3 tests)' "$RUNNER_TEMP/playback-tests.log"; then
  echo '::notice title=Android playback tests::All three Media3 and MPV local playback tests passed.'
else
  grep -E '^INSTRUMENTATION_STATUS: (class|test|stack)=' "$RUNNER_TEMP/playback-tests.log" | tail -12 |
    sed 's/^/::error title=Android playback tests::/'
  exit 1
fi
