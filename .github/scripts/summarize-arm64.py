"""Summarize fixed counters from an earlier ARM64 job without fitting them into its annotation limit."""
from pathlib import Path
import re
import json
import math
import statistics
import sys
import atexit
from startup_evidence import verified_labels

root = Path(sys.argv[1])


def read(name):
    files = list(root.rglob(name))
    return files[0].read_text().splitlines() if len(files) == 1 else []


# GitHub records only ten notices per step and fifty per job.
batches = [""]

def notice(title, value):
    text = str(value).replace("%", "%25").replace("\n", " ")[:600]
    entry = f"{title} {text} | "
    if len(batches[-1]) + len(entry) > 2800:
        batches.append("")
    batches[-1] += entry


@atexit.register
def flush():
    for batch in batches:
        if batch:
            print(f"::notice title={sys.argv[2]}::{batch}")


if sys.argv[2] == "results":
    for line in read("integrated-results.txt") + read("transfer-samples.txt"):
        if line.startswith(("PASS","FAIL","DIRECT")):
            notice("Production",line)
    for line in read("recovery-samples.txt"):
        if line.startswith("origin "):
            notice("Original error",line)
    for name in ("None","Off","Srt","Ass"):
        rows = [line for line in read("immediate-results.txt") if "mpv"+name in line]
        failed = [line for line in rows if " PASS " not in line]
        long = [line for line in rows if "Long" in line]
        notice(name, f"n={len(rows)} failed={len(failed)} {failed[:2]} sustained={long}")
    for line in read("startup-results.txt") + read("codec-reference-results.txt"):
        notice("Timing or control",line)
elif sys.argv[2] == "transport":
    for line in read("transport-results.txt"):
        notice("Transport", line)
    for line in read("codec-results.txt"):
        notice("Production", line)
elif sys.argv[2] == "samples":
    samples = read("recovery-samples.txt")
    for route in ("screenLocal", "screenRemote", "screenRedirect", "screenTorrent", "tierLocal", "tierRemote", "tierSaved", "tierTorrent", "tierEac3", "tierRedirect"):
        rows = [dict(re.findall(r"(\w+)=([^ ]+)", s)) for s in samples if s.startswith("sample " + route + " ")]
        mpv = [r for r in rows if r.get("engine") == "Libmpv"]
        if mpv:
            notice(route, f"{len(mpv)} MPV samples, first {mpv[0]}, last {mpv[-1]}")
            gap = max([int(b["t"]) - int(a["t"]) for a,b in zip(mpv, mpv[1:])] or [0])
            displays = [r.split() for r in read("display-samples.txt") if r.startswith(route+" ")]
            frames = {r[2] for r in displays if int(r[4]) - int(r[3]) > 40}
            window = [r for r in mpv if 247000 <= int(r["position"]) <= 551500]
            if window:
                notice(route + " display", f"distinct central images={len(frames)}/{len(displays)}, window={window[0]['position']}..{window[-1]['position']} drops={window[0]['dropped']}..{window[-1]['dropped']}")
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
    records = verified_labels([json.loads(line) for line in read("startup.jsonl")], read("startup-samples.txt"))
    for key in ("ms","firstFrame","firstAudio","cpu"):
        for group in sorted({(r["revision"][:8],r["mode"]) for r in records}):
            data = sorted(r[key] for r in records if (r["revision"][:8],r["mode"]) == group and r.get(key) is not None)
            if data:
                notice(key, f"{group} count={len(data)} median={statistics.median(data)} p95={data[math.ceil(len(data)*.95)-1]} max={max(data)}")
    values = [line.split() for line in read("startup-samples.txt")]
    for group in sorted({(r[0],r[2]) for r in values}):
        runs = [r for r in values if (r[0],r[2]) == group]
        for index, key in enumerate(("cpu", "java", "native", "pss"), 4):
            data = [float(r[index]) for r in runs if r[index] != "None"]
            if data:
                notice(key, f"{group} n={len(data)} median={statistics.median(data)} p95={sorted(data)[math.ceil(len(data)*.95)-1]} max={max(data)}")
elif sys.argv[2] == "fixtures":
    for line in read("fixture-sha256.txt"):
        notice("Media", line)
elif sys.argv[2] == "intervals":
    for line in read("transfer-samples.txt"):
        if line.startswith(("transfer ", "window step=")):
            notice("Transfer step", line)
    # Retain the last audio evidence independently from the final EOF flag.
    for prefix in ("terminal ", "eof "):
        readings = [s for s in read("recovery-samples.txt") if s.startswith(prefix)]
        if readings:
            notice(prefix.strip(), f"count={len(readings)} last={readings[-1]}")
    for mode in ("None", "Off", "Srt", "Ass"):
        trials = [s for s in read("immediate-results.txt") if f"mpv{mode}" in s]
        for k in ("first", "delta"):
            data = [int(x) for t in trials for x in re.findall(rf" {k}=(\d+)", t)]
            if data:
                notice(mode + " " + k, f"n={len(data)} min={min(data)} median={statistics.median(data)} max={max(data)} ms")
    groups = {}
    for line in read("recovery-samples.txt"):
        if line.startswith("sample ") and "engine=Libmpv " in line:
            groups.setdefault(line.split()[1], []).append({k:int(v) for k,v in re.findall(r"(\w+)=(-?\d+)(?: |$)", line)})
    for route, samples in sorted(groups.items()):
        active = [s for s in samples if 245000 <= s.get("position",0) <= 551999 and s.get("audio",-1) >= 0 and s.get("video",-1) >= 0]
        if not active:
            continue
        delta = [abs(s["audio"] - s["position"]) for s in active]
        buf = [s["buffer"] for s in active if "buffer" in s]
        notice(route + " timeline", f"n={len(active)} med/max abs(audio-position)={statistics.median(delta)}/{max(delta)} ms buffer min/med={min(buf) if buf else None}/{statistics.median(buf) if buf else None} ms")
        if len(active) > 60:
            points = [min(active, key=lambda s: abs(s["position"]-p)) for p in range(247000,547001,60000)]
            notice(route + " drops", [(s["position"],s.get("dropped"),s["t"]) for s in points])
    # Preserve the strict acceptance verdict. Localize missing counter samples,
    # including the terminal one, separately from any discontinuities in position.
    for route, rows in sorted(groups.items()):
        if route != "tierLocal":
            continue
        required = {"t", "position", "audio", "video"}
        if not all(required <= row.keys() for row in rows):
            notice("Continuity", "incomplete sample fields")
            continue
        failures = [i for i, (a, b) in enumerate(zip(rows, rows[1:]), 1)
                    if any(b[key] <= a[key] for key in required) or b["t"] - a["t"] > 5000]
        notice("Continuity", f"{len(rows)} readings, non-progress or gap indices (0-based) {failures[:20]}, last two {rows[-2:]}")
        crossing = [s for s in rows if 243000 <= s["position"] <= 251000]
        notice("Crossing", str(crossing))
        notice("Linkage", [s for s in read("recovery-samples.txt") if s.startswith("linked ")])
