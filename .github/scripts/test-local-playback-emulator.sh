#!/usr/bin/env bash
set -euo pipefail

adb install --no-streaming androidApp/build/outputs/apk/full/debug/androidApp-full-debug.apk
adb install -t --no-streaming androidApp/build/outputs/apk/androidTest/full/debug/androidApp-full-debug-androidTest.apk
runner=$(adb shell pm list instrumentation com.nuviodebug.com | sed -n 's/^instrumentation:\([^ ]*\).*$/\1/p' | tr -d '\r')
test -n "$runner"
classes=com.nuvio.android.SubtitlePlaybackTest#exoPlayerStylesAndClearsTimedCaptions,com.nuvio.android.SubtitlePlaybackTest#libmpvStylesAndClearsTimedCaptions,com.nuvio.android.MpvSurfaceTest
adb shell am instrument -w -r -e class "$classes" "$runner" > "$RUNNER_TEMP/playback-tests.log"
awk '/^INSTRUMENTATION_STATUS: test=/{testname=$0}
     /^INSTRUMENTATION_STATUS_CODE: 0/{print "::notice title=Android playback test::" testname}
     /^INSTRUMENTATION_STATUS: stack=/{print "::error title=Android playback failure::" substr($0,1,350)}' "$RUNNER_TEMP/playback-tests.log"
matrix_ok=true
adb shell setprop log.tag.MpvTrial DEBUG
for cell in none:true none:false off:true off:false srt:true srt:false ass:true ass:false srt:true:hw srt:true:gpu; do
  IFS=: read -r variant paused option <<< "$cell"
  hardware=false
  gpu=GpuNext
  if [[ $option == hw ]]; then hardware=true; fi
  if [[ $option == gpu ]]; then gpu=Gpu; fi
  adb logcat -c
  adb shell am instrument -w -r -e variant "$variant" -e paused "$paused" -e hardware "$hardware" -e gpu "$gpu" \
    -e class com.nuvio.android.SubtitlePlaybackTest#mpvClockMatrix "$runner" > "$RUNNER_TEMP/$cell.log"
  result=PASS
  if ! grep -q 'OK (1 test)' "$RUNNER_TEMP/$cell.log"; then result=FAIL; matrix_ok=false; fi
  proof=$(adb logcat -d -v raw -s MpvTrial:I | tail -2 | tr '\n' ' ')
  echo "$cell $result $proof" >> "$RUNNER_TEMP/matrix-results"
done
[[ $matrix_ok == true ]] || exit 1
if grep -q 'OK (3 tests)' "$RUNNER_TEMP/playback-tests.log"; then
  echo '::notice title=Android playback tests::All three Media3 and MPV local playback tests passed.'
else
  echo '::error title=Android playback tests::Playback suite incomplete.'
  exit 1
fi
