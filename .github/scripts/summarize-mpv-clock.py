"""Report renderer, clock and dispatch evidence without publishing logcat."""
from pathlib import Path
import re
import sys

text = Path(sys.argv[1]).read_text()
trials = re.split(r'(?m)^([0-9]+ [a-z:]+ (?:FAIL|PASS))$', text)
for i in range(1, len(trials), 2):
    label, data = trials[i:i+2]
    if "original" in label:
        print(f"::notice title=Caption {label}::{[line for line in data.splitlines() if line.startswith(('stage=first-caption', 'stage=cleared'))]}")
    if "FAIL" not in label:
        continue
    frames = [line for line in data.splitlines() if line.startswith("compat=")]
    flags = [line for line in data.splitlines() if line.startswith("SubtitlePlaybackTest.kt:")]
    cause = [l for l in data.splitlines() if l.startswith(("Process", "INSTRUMENTATION", "Fatal", "SIG", "#", "stage="))]
    print(f"::notice title={label}::polls={len(frames)} blocked={'dispatcher=blocked' in data} "
          f"fallback={'compat=true' in data} {flags[:3]} {cause[-8:]} {frames[-1:]}")

# Each invocation owns a new surface and measures time since construction.
from statistics import median
for name in ("initialize", "created", "bound", "load", "loaded"):
    times = [int(t) for t in re.findall(rf"^stage={name} elapsed=(\d+)", text, re.M)]
    if times:
        print(f"::notice title=MPV {name}::n={len(times)} median={median(times)} max={max(times)} ms")
print(f"::notice title=Dispatcher::blocked={text.count('dispatcher=blocked')} fallback polls={text.count('compat=true')}")

# Difference within the same successful trial. Never subtract percentiles or
# pair a missing stage with the next attempt. Old archives lack request/dispatch.
from math import ceil
intervals = {}
for label, sample in zip(trials[1::2], trials[2::2]):
    if not label.endswith(" PASS"):
        continue
    stages = {}
    for stage, ms in re.findall(r"^stage=([a-z]+) elapsed=(\d+)", sample, re.M):
        stages.setdefault(stage, []).append(int(ms))
    def interval(name, start, end):
        if any(len(stages.get(k, ())) != 1 for k in (*start, end)):
            return
        duration = stages[end][0] - max(stages[k][0] for k in start)
        if duration >= 0:
            intervals.setdefault(name, []).append(duration)

    interval("create", ("initialize",), "created")
    interval("attach", ("created",), "bound")
    interval("bound-load", ("bound",), "load")
    interval("queue", ("request", "bound"), "dispatch")
    interval("setup", ("dispatch",), "load")
    interval("load-loaded", ("load",), "loaded")

if intervals:
    print("::notice title=MPV intervals::ms per trial (n/median/p95) " + " ".join(
        f"{key}={len(values)}/{median(values)}/{sorted(values)[ceil(len(values)*.95)-1]}"
        for key, values in intervals.items()))
