#!/usr/bin/env bash
set -euo pipefail
umask 077
fixture="${RUNNER_TEMP:?}/nuvio-hls"
resources="androidApp/build/generated/playback-fixture/res"
mkdir -p "$fixture" "$resources/xml" "$resources/raw"
# Only the short-lived public trust anchor enters the internal resources.
openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj /CN=NuvioFixtureCA \
    -addext basicConstraints=critical,CA:TRUE -keyout "$fixture/ca.key" -out "$resources/raw/fixture_ca.pem" 2>/dev/null
openssl req -newkey rsa:2048 -nodes -subj /CN=localhost -keyout "$fixture/server.key" -out "$fixture/server.csr" 2>/dev/null
printf 'subjectAltName=DNS:localhost,IP:10.0.2.2\nbasicConstraints=CA:FALSE\nextendedKeyUsage=serverAuth\n' > "$fixture/server.ext"
openssl x509 -req -in "$fixture/server.csr" -CA "$resources/raw/fixture_ca.pem" -CAkey "$fixture/ca.key" \
    -days 1 -set_serial 1 -extfile "$fixture/server.ext" -out "$fixture/server.pem"
openssl verify -verify_hostname localhost -CAfile "$resources/raw/fixture_ca.pem" "$fixture/server.pem"
sed '/<\/network-security-config>/i\    <domain-config cleartextTrafficPermitted="true"><domain includeSubdomains="false">localhost</domain><trust-anchors><certificates src="@raw/fixture_ca"/></trust-anchors></domain-config>' \
    composeApp/src/androidMain/res/xml/network_security_config.xml > "$resources/xml/network_security_config.xml"
cd "$fixture"
openssl rand 16 > media.key
printf 'media.key\n%s/media.key\n00000000000000000000000000000000\n' "$fixture" > key.info
ffmpeg -loglevel error -y -f lavfi -i testsrc2=size=320x180:rate=24 \
    -f lavfi -i sine=frequency=440:sample_rate=48000 -t 22 -c:v libx264 -preset ultrafast \
    -pix_fmt yuv420p -g 48 -sc_threshold 0 -c:a aac -f hls -hls_time 2 -hls_list_size 0 \
    -hls_flags single_file -hls_key_info_file key.info media.m3u8
ffmpeg -loglevel error -y -f lavfi -i sine=frequency=660:sample_rate=48000 -t 22 -c:a aac \
    -f hls -hls_time 2 -hls_list_size 0 -hls_flags single_file -hls_key_info_file key.info audio.m3u8
grep -q '^#EXT-X-BYTERANGE:' media.m3u8
grep -q '^#EXT-X-KEY:METHOD=AES-128' media.m3u8
ffmpeg -loglevel error -allowed_extensions ALL -i media.m3u8 -t 11 -f null -
ffmpeg -loglevel error -y -f lavfi -i testsrc2=size=360x200 -frames:v 1 -threads 1 artwork.png
ffmpeg -loglevel error -y -f lavfi -i testsrc2=size=320x180:rate=24 \
    -f lavfi -i sine=frequency=440:sample_rate=48000 -t 90 -c:v libx264 -preset ultrafast \
    -pix_fmt yuv420p -g 48 -sc_threshold 0 -c:a aac -f hls -hls_time 2 -hls_list_size 0 live.m3u8
ffmpeg -loglevel error -y -f lavfi -i color=c=blue:size=320x180:rate=24 \
    -f lavfi -i sine=frequency=440:sample_rate=48000 -t 180 -c:v libx264 -preset ultrafast \
    -c:a aac -b:a 32k -movflags +faststart preview.mp4
# Same audio/video timeline in every representation.
ffmpeg -loglevel error -y -f lavfi -i testsrc2=size=320x180:rate=24 \
    -f lavfi -i sine=frequency=440:sample_rate=48000 -t 40 -c:v libx264 -preset ultrafast \
    -pix_fmt yuv420p -g 48 -sc_threshold 0 -c:a aac -movflags +faststart vod.mp4
ffmpeg -loglevel error -y -i vod.mp4 -c copy -f nut fixture.nut
ffmpeg -loglevel error -y -i vod.mp4 -c copy -f matroska vod.mkv
ffmpeg -loglevel error -y -i vod.mp4 -c copy -f mpegts vod.ts
ffmpeg -loglevel error -y -i vod.mp4 -c copy -f dash -seg_duration 2 vod.mpd
ffmpeg -loglevel error -y -i vod.mp4 -c copy -f hls -hls_time 2 -hls_list_size 0 vod.m3u8
cp vod.mpd single.mpd
python3 "$GITHUB_WORKSPACE/.github/scripts/prepare-variant-transitions.py" "$fixture"
# A long, continuous timeline for rolling playlists and dynamic MPDs.
ffmpeg -loglevel error -y -f lavfi -i testsrc2=size=320x180:rate=24 \
    -f lavfi -i sine=frequency=440:sample_rate=48000 -t 300 -c:v libx264 -preset ultrafast \
    -pix_fmt yuv420p -g 48 -sc_threshold 0 -c:a aac -movflags +faststart rolling.mp4
ffmpeg -loglevel error -y -i rolling.mp4 -c copy -f hls -hls_time 2 -hls_list_size 0 rolling.m3u8
ffmpeg -loglevel error -y -i rolling.mp4 -c copy -f dash -seg_duration 2 \
    -init_seg_name 'start-$RepresentationID$.m4s' -media_seg_name 'part-$RepresentationID$-$Number$.m4s' rolling.mpd
