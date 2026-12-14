"""Report renderer, clock and dispatch evidence without publishing logcat."""
from pathlib import Path
import re
import sys

text = Path(sys.argv[1]).read_text()
trials = re.split(r'(?m)^([1-3] [a-z:]+ (?:FAIL|PASS))$', text)
for i in range(1, len(trials), 2):
    label, data = trials[i:i+2]
    if "FAIL" not in label:
        continue
    frames = [line for line in data.splitlines() if line.startswith("compat=")]
    flags = [line for line in data.splitlines() if line.startswith("SubtitlePlaybackTest.kt:")]
    print(f"::notice title={label}::polls={len(frames)} blocked={'dispatcher=blocked' in data} "
          f"fallback={'compat=true' in data} {flags[:3]} {frames[-1:]}")
