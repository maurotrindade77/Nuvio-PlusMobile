"""Compare the unchanged signed FormatFixture checkpoint. No provider URLs."""
from pathlib import Path
import math
import re
import runpy
import statistics
import time

media = runpy.run_path(str(Path(__file__).with_name("verify-playback-media.py")))
adb, fixture, candidate = media["adb"], media["fixture"], media["package"]
baseline = "com.nuvio.plus.performance.teste166"
component = "/com.nuvio.app.features.player.PlaybackFixtureActivity"
if baseline == candidate or not list((fixture.parent/"beta8").glob("*.apk")):
    print("::warning title=Comparison::Missing independent installed beta.8")
    raise SystemExit(0)

adb("root")
adb("wait-for-device")
adb("shell", "pm", "enable", baseline + component)
adb("shell", "am", "force-stop", baseline)
# Restore the default DNS after the synthetic persistence check.
adb("shell", "sed", "-i", "s/true/false/g", f"/data/user/0/{baseline}/shared_prefs/app_network.xml")
seed = media["ui"]["seed_guest"]
seed.__globals__["PACKAGE"] = baseline
seed()
adb("root")
adb("wait-for-device")
media["serve"]()
for port in ("tcp:18080", "tcp:18443"):
    adb("reverse", port, port)

samples = {}
output = fixture.parent/"startup-results.txt"
for iteration in range(10):
    for package in (baseline, candidate, candidate, baseline):
        cold = iteration % 2 == 0
        if cold:
            adb("shell", "am", "force-stop", package)
        adb("shell", "am", "start", "-W", "-n", package + "/com.nuvio.app.launcher.AppIconDefault")
        time.sleep(1)
        adb("logcat", "-c")
        adb("shell", "am", "start", "-W", "-n", package + component, "--es", "scenario", "formats")
        result = None
        deadline = time.monotonic() + 15
        while time.monotonic() < deadline:
            events = media["events"]()
            completed = re.search(r'format=0 position=\d+ elapsed=(\d+)', ' '.join(events))
            if completed:
                result = int(completed[1])
                break
            if any(line.startswith('FAIL') for line in events):
                break
            time.sleep(.25)
        adb("shell", "input", "keyevent", "BACK")
        samples.setdefault((package, cold), []).append(result)
        if samples[package, cold].count(None) >= 3:
            print(f"::warning title=Comparison::Three missing checkpoints for {package}, cold={cold}")
            break
    else:
        continue
    break
for (package, cold), attempts in samples.items():
    valid = sorted(n for n in attempts if n is not None)
    metrics = f"median={statistics.median(valid)} p95={valid[math.ceil(len(valid)*.95)-1]} worst={max(valid)}" if valid else "no data"
    with output.open("a") as report:
        print(f"::notice title=HLS 2.6s checkpoint::{package} forceStop={cold} n={len(valid)} failures={attempts.count(None)} {metrics} ms raw={attempts}", file=report)
    adb("shell", "am", "force-stop", package)
