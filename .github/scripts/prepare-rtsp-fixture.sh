#!/usr/bin/env bash
set -euo pipefail
dir="${RUNNER_TEMP:?}/nuvio-hls"
curl -fsSL --retry 2 --max-time 45 https://github.com/bluenviron/mediamtx/releases/download/v1.22.1/mediamtx_v1.22.1_linux_amd64.tar.gz -o "$dir/server.tar.gz"
printf '%s  %s\n' 654fefeaefacec7af6b439ab918cddef24189111a50a6df23ee29aa0c0c31d13 "$dir/server.tar.gz" | sha256sum --check
tar -xzf "$dir/server.tar.gz" -C "$dir" mediamtx
