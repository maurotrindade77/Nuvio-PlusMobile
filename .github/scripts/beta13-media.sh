#!/usr/bin/env bash
set -euo pipefail
cd "${RUNNER_TEMP:?}/nuvio-hls"
cp fixture-sha256.txt low-headers.txt ../audit/
if [[ "$SUITE" == avc ]]; then
    ffmpeg -nostdin -loglevel error -stream_loop 2 -i avc.mkv -map 0 -c copy -t 1400 long-avc.mkv
    sha256sum long-avc.mkv >> ../audit/fixture-sha256.txt
fi
for clip in low.mkv long-avc.mkv; do
    [[ -f "$clip" ]] || continue
    ffprobe -v error -show_entries stream=index,codec_name,profile,pix_fmt,level,r_frame_rate,width,height:stream_tags=duration:format=duration -of json "$clip" > "../audit/$clip.json"
    for stream in v a; do
        ffprobe -v error -select_streams "$stream" -show_packets -show_entries packet=pts_time,duration_time -of csv=p=0 "$clip" | tail -n 16 > "../audit/$clip-$stream-pts.txt"
    done
done
