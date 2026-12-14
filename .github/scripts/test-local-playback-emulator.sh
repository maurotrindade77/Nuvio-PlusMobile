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
adb shell am instrument -w -r -e class com.nuvio.android.PlaybackDocumentsTest "$runner" > "$RUNNER_TEMP/document.log"
document_ok=false
if grep -Eq '^OK \(1 test\)[[:space:]]*$' "$RUNNER_TEMP/document.log"; then
    document_ok=true
    echo "::notice title=Document lifecycle::PASS grant, play, seek while paused, rotate, resume, revoke, deny reopening"
else
    grep -oE '([[:alnum:]]+(Exception|Error)|PlaybackDocumentsTest.kt:[0-9]+)' "$RUNNER_TEMP/document.log" | head -8 | paste -sd " " | sed "s/^/::warning title=Document lifecycle::/" || true
fi
matrix_ok=true
adb shell setprop log.tag.MpvTrial DEBUG
echo "::notice title=Environment::API $(adb shell getprop ro.build.version.sdk) ABI $(adb shell getprop ro.product.cpu.abi) pages $(adb shell getconf PAGE_SIZE)"
for round in {1..10}; do
cells=(none:false off:false srt:false ass:false)
if (( round <= 3 )); then
  cells=(original none:true none:false off:true off:false srt:true srt:false ass:true ass:false srt:true:hw srt:true:gpu)
fi
for cell in "${cells[@]}"; do
  IFS=: read -r variant paused option <<< "$cell"
  paused=${paused:-true}
  hardware=false
  gpu=GpuNext
  if [[ $option == hw ]]; then hardware=true; fi
  if [[ $option == gpu ]]; then gpu=Gpu; fi
  adb logcat -c
  adb shell am force-stop com.nuviodebug.com
  method=mpvClockMatrix
  if [[ $cell == original ]]; then method=libmpvStylesAndClearsTimedCaptions; fi
  raw="$RUNNER_TEMP/$round-$cell.log"
  timeout 150 adb shell am instrument -w -r -e variant "$variant" -e paused "$paused" -e hardware "$hardware" -e gpu "$gpu" \
    -e class "com.nuvio.android.SubtitlePlaybackTest#$method" "$runner" > "$raw" || true
  result=PASS
  if ! grep -Eq '^OK \(1 test\)[[:space:]]*$' "$raw"; then result=FAIL; matrix_ok=false; fi
  if [[ $result == FAIL ]]; then
    grep -oE '([[:alnum:]]+(Exception|Error)|[[:alnum:]]+[.]kt:[0-9]+|[[:alnum:]]+[.]java:[0-9]+)' "$raw" | head -15 | paste -sd ' ' | sed "s/^/::warning title=Failure $round $cell::/" || true
  fi
  echo "$round $cell $result" >> "$RUNNER_TEMP/matrix-results"
  {
    echo "$round $cell $result"
    adb logcat -d -v raw -s MpvTrial:I '*:S' | grep -E '^(compat=|position=|dispatcher=|stage=)' || true
    adb logcat -d -b crash -v raw | grep -oE 'Fatal signal [0-9]+|SIG(SEGV|ABRT|BUS|ILL)|#[0-9]+ pc [0-9a-f]+ +[^ ]+\.so' | sed -E 's, +[^ ]*/([^ /]+\.so), \1,g' | head -10 || true
    grep -oE 'Process crashed|Process died|INSTRUMENTATION_(FAILED|CODE): [-0-9]+|[[:alnum:]]+Exception' "$raw" | head -4 || true
    grep -oE '([[:alnum:]]+Exception|[[:alnum:]]+Error|SubtitlePlaybackTest.kt:[0-9]+)' "$raw" | head -8 || true
  } >> "$RUNNER_TEMP/mpv-samples.txt"
done
done
[[ $matrix_ok == true && $document_ok == true ]] || exit 1
if grep -q 'OK (3 tests)' "$RUNNER_TEMP/playback-tests.log"; then
  echo '::notice title=Android playback tests::All three Media3 and MPV local playback tests passed.'
else
  echo '::error title=Android playback tests::Playback suite incomplete.'
  exit 1
fi
