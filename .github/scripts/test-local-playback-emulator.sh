#!/usr/bin/env bash
set -euo pipefail

adb install --no-streaming androidApp/build/outputs/apk/full/debug/androidApp-full-debug.apk
adb install -t --no-streaming androidApp/build/outputs/apk/androidTest/full/debug/androidApp-full-debug-androidTest.apk
runner=$(adb shell pm list instrumentation com.nuviodebug.com | sed -n 's/^instrumentation:\([^ ]*\).*$/\1/p' | tr -d '\r')
test -n "$runner"
classes=com.nuvio.android.SubtitlePlaybackTest,com.nuvio.android.MpvSurfaceTest
adb shell am instrument -w -r -e class "$classes" "$runner" > "$RUNNER_TEMP/playback-tests.log"
awk '/^INSTRUMENTATION_STATUS: test=/{testname=$0}
     /^INSTRUMENTATION_STATUS_CODE: 0/{print "::notice title=Android playback test::" testname}
     /^INSTRUMENTATION_STATUS: stack=/{print "::error title=Android playback failure::" substr($0,1,350)}' "$RUNNER_TEMP/playback-tests.log"
if grep -q 'OK (3 tests)' "$RUNNER_TEMP/playback-tests.log"; then
  echo '::notice title=Android playback tests::All three Media3 and MPV local playback tests passed.'
else
  echo '::error title=Android playback tests::Playback suite incomplete.'
  exit 1
fi
