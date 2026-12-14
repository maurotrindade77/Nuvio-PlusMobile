#!/usr/bin/env bash
set -euo pipefail
cd "${RUNNER_TEMP:?}/nuvio-hls"
cat > marker.srt <<'END'
1
00:00:00,500 --> 00:00:02,000
Início

2
00:04:07,000 --> 00:04:09,000
Retomada
END
for item in avc hevc main10 eac3; do
    video=libx264
    audio=aac
    pix=yuv420p
    opts=(-sc_threshold 0)
    if [[ $item == hevc || $item == main10 ]]; then
        video=libx265
        opts=(-x265-params 'level-idc=5.0:keyint=48:min-keyint=48:scenecut=0:pools=2:log-level=error')
        if [[ $item == main10 ]]; then pix=yuv420p10le; fi
    elif [[ $item == eac3 ]]; then audio=eac3; fi
    ffmpeg -nostdin -loglevel error -y -f lavfi -i testsrc2=s=1920x1080:r=24 \
      -vf "drawbox=x=0:y=0:w=180:h=180:color=white:t=fill:enable='lt(mod(t,1),0.1)'" \
      -t 4 -c:v "$video" -pix_fmt "$pix" -preset ultrafast -crf 32 -threads 2 -g 48 "${opts[@]}" cycle.mkv
    ffmpeg -nostdin -loglevel error -y -stream_loop 138 -i cycle.mkv \
      -f lavfi -i 'aevalsrc=0.2*sin(2*PI*440*t)*lt(mod(t\,1)\,0.1):s=48000' -i marker.srt \
      -map 0:v -map 1:a -map 2:s -t 555 -c:v copy -c:a "$audio" -ac 2 -c:s srt -metadata:s:s:0 language=por "$item.mkv"
    ffprobe -v error -show_streams -show_format -of json "$item.mkv" > "$item.json"
    python3 - "$item" <<'PY'
import sys,json
name = sys.argv[1]
data = json.load(open(name + '.json'))
v,a,s=data['streams']
assert float(data['format']['duration']) > 547
assert (v['width'],v['height'],v['r_frame_rate']) == (1920,1080,'24/1')
assert v['codec_name'] == ('hevc' if name in ('hevc','main10') else 'h264')
assert v['pix_fmt'] == ('yuv420p10le' if name=='main10' else 'yuv420p')
if name=='main10':
    assert v['profile']=='Main 10' and v['level']==150
assert a['codec_name']==('eac3' if name=='eac3' else 'aac') and a['channels']==2 and a['sample_rate']=='48000'
assert s['codec_name']=='subrip'
print(f"::notice title=Fixture {name}::{v['profile']} {v['level']} {v['pix_fmt']} {a['codec_name']} {data['format']['duration']}s")
PY
    sha256sum "$item.mkv" | tee -a fixture-sha256.txt
done
ffmpeg -nostdin -loglevel error -y -i main10.mkv -map 0 -c copy -c:a eac3 main10-eac3.mkv
ffprobe -v error -show_streams -show_format -of json main10-eac3.mkv > main10-eac3.json
sha256sum main10-eac3.mkv marker.srt | tee -a fixture-sha256.txt

# Preserve the high-tier control above. Encode the new bitstream with x265's main tier.
ffmpeg -nostdin -loglevel error -y -f lavfi -i testsrc2=s=1920x1080:r=24 \
  -vf "drawbox=x=0:y=0:w=180:h=180:color=white:t=fill:enable='lt(mod(t,1),0.1)'" \
  -t 4 -c:v libx265 -pix_fmt yuv420p10le -preset ultrafast -crf 32 -threads 2 -g 48 \
  -x265-params 'level-idc=5.0:high-tier=0:keyint=48:min-keyint=48:scenecut=0:pools=2:log-level=error' main-tier.mkv
ffmpeg -nostdin -loglevel error -y -stream_loop 359 -i main-tier.mkv \
  -f lavfi -i 'aevalsrc=0.2*sin(2*PI*440*t)*lt(mod(t\,1)\,0.1):s=48000' -i marker.srt \
  -map 0:v -map 1:a -map 2:s -t 1434 -c:v copy -c:a aac -ac 2 -c:s srt -metadata:s:s:0 language=por low.mkv
ffmpeg -nostdin -loglevel error -y -i low.mkv -map 0 -c copy -c:a eac3 -c:s ass low-eac3.mkv
for name in low low-eac3; do
    ffprobe -v error -show_streams -show_format -of json "$name.mkv" > "$name.json"
    ffmpeg -nostdin -v info -i "$name.mkv" -c:v copy -an -sn -frames:v 1 -bsf:v trace_headers -f null - 2>&1 |
        grep -E 'general_(tier_flag|profile_idc|level_idc|profile_compatibility_flag\[2\])' > "$name-headers.txt"
    grep -Eq 'general_tier_flag.*= 0$' "$name-headers.txt"
    grep -Eq 'general_level_idc.*= 150$' "$name-headers.txt"
    python3 - "$name" <<'PY'
import sys,json
name = sys.argv[1]
data = json.load(open(name+'.json'))
v,a,s = data['streams']
assert (v['profile'], v['level'], v['width'], v['height'], v['pix_fmt']) == ('Main 10', 150, 1920,1080,'yuv420p10le')
assert abs(float(data['format']['duration']) - 1434) < 1
assert (a['codec_name'], s['codec_name']) == (('aac','subrip') if name=='low' else ('eac3','ass'))
print(f"::notice title=Main tier::{name} {v['profile']} {v['level']} {data['format']['duration']}s {a['codec_name']} {s['codec_name']}")
PY
    sha256sum "$name.mkv" >> fixture-sha256.txt
done

ffmpeg -nostdin -loglevel error -y -stream_loop 5 -i "$GITHUB_WORKSPACE/testFixtures/subtitles/video.mp4" -t 82 -c copy sustained.mp4
