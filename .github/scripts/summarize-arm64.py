"""Summarize fixed counters from an earlier ARM64 job without fitting them into its annotation limit."""
from pathlib import Path
import re
import statistics
import sys

root = Path(sys.argv[1])


def read(name):
    files = list(root.rglob(name))
    return files[0].read_text().splitlines() if len(files) == 1 else []


def notice(title, value):
    text = str(value).replace("%", "%25").replace("\n", " ")[:600]
    print(f"::notice title={title}::{text}")


if sys.argv[2] == "results":
    for line in read("integrated-results.txt"):
        notice("Production", line)
elif sys.argv[2] == "samples":
    samples = read("recovery-samples.txt")
    for route in ("screenLocal", "screenRemote", "screenRedirect", "screenTorrent"):
        rows = [dict(re.findall(r"(\w+)=([^ ]+)", s)) for s in samples if s.startswith("sample " + route + " ")]
        mpv = [r for r in rows if r.get("engine") == "Libmpv"]
        if mpv:
            notice(route, f"{len(mpv)} MPV samples, first {mpv[0]}, last {mpv[-1]}")
            gap = max([int(b["t"]) - int(a["t"]) for a,b in zip(mpv, mpv[1:])] or [0])
            notice(route + " counters", f"max interval {gap} ms, software {sum(r.get('software') == 'true' for r in mpv)} samples, elapsed {int(mpv[-1]['t']) - int(mpv[0]['t'])} ms")
    torrent = [line for line in samples if line.startswith("p2p ")]
    notice("Engine", f"{len(torrent)} samples, first {torrent[:2]}, last {torrent[-2:]}")
elif sys.argv[2] == "controls":
    for line in read("codec-results.txt") + read("live-results.txt"):
        if line.startswith("::"):
            line = line.split("::")[-1]
        if "avc" in line or "eac3" in line or "file-" not in line and "range-" not in line:
            notice("Control", line)
elif sys.argv[2] == "performance":
    values = [line.split() for line in read("startup-samples.txt")]
    for group in sorted({(r[0],r[2]) for r in values}):
        runs = [r for r in values if (r[0],r[2]) == group]
        for index, key in enumerate(("cpu", "java", "native", "pss"), 4):
            data = [float(r[index]) for r in runs if r[index] != "None"]
            if data:
                notice(key, f"{group} n={len(data)} median={statistics.median(data)} max={max(data)}")
elif sys.argv[2] == "fixtures":
    for line in read("fixture-sha256.txt"):
        notice("Media", line)
