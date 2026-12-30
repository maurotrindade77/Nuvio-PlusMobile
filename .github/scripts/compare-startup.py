"""Compare the unchanged signed FormatFixture checkpoint. No provider URLs."""
from pathlib import Path
import math
import json
import os
import re
import runpy
import statistics
import time
from startup_evidence import TRIAL

BASE = TRIAL.revision

media = runpy.run_path(str(Path(__file__).with_name("verify-playback-media.py")))
adb, fixture, candidate = media["adb"], media["fixture"], media["package"]
baseline = TRIAL.package(True)
assert candidate == TRIAL.package(False)
component = "/com.nuvio.app.features.player.PlaybackFixtureActivity"
if baseline == candidate or not list((fixture.parent/f"beta{TRIAL.control}").glob("*.apk")):
    print(f"::warning title=Comparison::Missing independent installed beta.{TRIAL.control}")
    raise SystemExit(0)

adb("root")
adb("wait-for-device")
for pkg in (baseline,candidate):
    path = adb("shell","pm","path",pkg).decode().strip().removeprefix("package:")
    digest = adb("shell","sha256sum",path).decode().split()[0]
    from hashlib import sha256
    expected = TRIAL.digest if pkg==baseline else sha256(
        (fixture.parent/(os.environ["OPTIMIZED_APK"]+".apk")).read_bytes()).hexdigest()
    assert digest == expected
    with (fixture.parent/"package-samples.txt").open("a") as report:
        print(pkg,digest,BASE if pkg==baseline else os.environ["GITHUB_SHA"],file=report)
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

# Exercise the original isolated decoder against the exact same two inputs.
original = media["exercise"].__globals__
original["package"] = baseline
try:
    downloads = f"/data/user/0/{baseline}/files/downloads"
    uid = int(adb("shell", "stat", "-c", "%u", f"/data/user/0/{baseline}"))
    adb("shell", "mkdir", "-p", downloads)
    import subprocess
    subprocess.run(["adb", "push", fixture / "main10.mkv", downloads + "/main10.mkv"], check=True, timeout=180)
    adb("shell", f"chown -R {uid}:{uid} {downloads} && restorecon -R {downloads}")
    for route in ("file-main10", "range-main10"):
        try:
            result = media["exercise"](route)
        except Exception as failure:
            result = "FAIL " + type(failure).__name__
        with (fixture.parent/"codec-reference-results.txt").open("a") as report:
            print(f"::notice title=Original beta.{TRIAL.control} {route}::{result}", file=report)
finally:
    original["package"] = candidate

samples = {}
output = fixture.parent/"startup-results.txt"
def ticks(package):
    try:
        fields = adb("shell", f"cat /proc/$(pidof -s {package})/stat").decode().rsplit(")", 1)[1].split()
        return int(fields[11]) + int(fields[12])
    except Exception:
        return None

try:
    hz = int(adb("shell", "getconf", "CLK_TCK"))
except Exception:
    hz = None
for iteration in range(20):
    for package in (baseline, candidate, candidate, baseline):
        cold = iteration % 2 == 0
        if cold:
            adb("shell", "am", "force-stop", package)
        adb("shell", "am", "start", "-W", "-n", package + "/com.nuvio.app.launcher.AppIconDefault")
        time.sleep(1)
        adb("logcat", "-c")
        before = ticks(package)
        began = time.monotonic()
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
        after = ticks(package)
        cpu = (100*(after-before)/hz/(time.monotonic()-began)
               if hz and after is not None and before is not None and after > before else None)
        row = dict(revision=BASE if package==baseline else os.environ["GITHUB_SHA"],
                   scenario="hls", mode="cold" if cold else "warm", environment="arm64-translated-api36",
                   attempt=len(samples.get((package,cold),[]))+1, metric="checkpoint2600", ms=result, cpu=cpu)
        timing = re.search(r"frameMs=(\d+) audioMs=(\d+)", " ".join(events))
        if timing:
            row.update(firstFrame=int(timing[1]),firstAudio=int(timing[2]))
        with (fixture.parent/"startup.jsonl").open("a") as out:
            print(json.dumps(row),file=out)
        try:
            memory = adb("shell", "dumpsys", "meminfo", package).decode()
            values = {k: re.search(k + r":\s+(\d+)", memory) for k in ("Java Heap", "Native Heap", "TOTAL PSS")}
            with (fixture.parent/"startup-samples.txt").open("a") as raw:
                print(package, iteration, cold, result, cpu,
                      *[v[1] if v else None for v in values.values()], file=raw)
        except Exception:
            print("Metric unavailable")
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

# Isolated A/B window on the same emulator, fixture and 247 s start point.
# Keep the extra transfer separate from the unloaded pair and long-run evidence.
def compare_main10():
    clip = fixture / "main10.mkv"
    digest = sha256()
    with clip.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    sha = digest.hexdigest()
    output = fixture.parent / "paired-vod-samples.txt"
    for app in (baseline, candidate):
        dest = f"/data/user/0/{app}/files/downloads"
        if app == candidate:
            uid = int(adb("shell", "stat", "-c", "%u", f"/data/user/0/{app}"))
            adb("shell", "mkdir", "-p", dest)
            subprocess.run(["adb", "push", str(clip), dest + "/main10.mkv"], check=True, timeout=180)
            adb("shell", f"chown -R {uid}:{uid} {dest} && restorecon -R {dest}")
        assert adb("shell", "sha256sum", dest + "/main10.mkv").decode().split()[0] == sha
        adb("shell", "am", "force-stop", app)
    for app, transfer in ((baseline, False), (candidate, False), (candidate, True)):
        try:
            adb("logcat", "-c")
            adb("shell", "am", "start", "-W", "-n", app + "/com.nuvio.app.launcher.AppIconDefault")
            time.sleep(2)
            adb("shell", "am", "start", "-W", "-n", app + component, "--es", "scenario",
                "screenLocal", "--ez", "offlineTransfer", str(transfer).lower())
            end = time.monotonic() + 86
            while True:
                lines = [line for line in media["events"]() if line.startswith(
                    ("sample screenLocal ", "origin screenLocal ", "linked screenLocal ",
                     "codec screenLocal ", "offline ", "FAIL screenLocal"))]
                positions = [int(m[1]) for line in lines if (m := re.search(r"position=(\d+)", line))]
                completed = any(line == "offline state=Completed bytes=" + str((fixture / "vod.mp4").stat().st_size)
                                for line in lines)
                reached = max(positions, default=0) >= 277000
                if reached and (not transfer or completed):
                    break
                if time.monotonic() >= end or any(line.startswith("FAIL") for line in lines):
                    break
                time.sleep(1)
            with output.open("a") as out:
                print(f"app={app} transfer={transfer} media={sha} start=247000 reached={reached} completed={completed}", file=out)
                print(*lines, sep="\n", file=out)
            if not reached or transfer and not completed:
                print(f"::warning title=Offline comparison::Incomplete sample for {app}, transfer={transfer}")
        finally:
            adb("shell", "am", "force-stop", app)


compare_main10()


def compare_offline():
    """Run outside the paired window so redirects cannot affect its timing."""
    def run(scenario, label, timeout):
        adb("logcat", "-c")
        adb("shell", "am", "start", "-W", "-n", candidate + "/com.nuvio.app.launcher.AppIconDefault")
        time.sleep(2)
        adb("shell", "am", "start", "-W", "-n", candidate + component, "--es", "scenario", scenario)
        deadline = time.monotonic() + timeout
        while True:
            lines = [line for line in media["events"]() if line.startswith(
                (label + " ", "PASS " + label, "FAIL " + label))]
            if any(line.startswith(("PASS ", "FAIL ")) for line in lines) or time.monotonic() >= deadline:
                return lines
            time.sleep(1)

    clip = fixture / "vod.mp4"
    size = clip.stat().st_size
    digest = sha256(clip.read_bytes()).hexdigest()
    names = ("offline", "offline-missing.mp4", "offline-upgrade.mp4", "offline-target.mp4", "offline-denied.mp4",
             "offline-compat.mp4", "offline-full.mp4")
    queue = run("offlineQueue", "queue", 255)
    adb("shell", "am", "force-stop", candidate)
    for port in ("tcp:18080", "tcp:18443"):
        adb("reverse", "--remove", port)
    try:
        saved = run("offlineSaved", "saved", 45)
    finally:
        adb("shell", "am", "force-stop", candidate)
        for port in ("tcp:18080", "tcp:18443"):
            adb("reverse", port, port)
    calls = [media["counts"][key] for key in names]
    with (fixture.parent / "offline-results.txt").open("w") as out:
        print(*queue, *saved, sep="\n", file=out)
        print(f"expected bytes={size} sha={digest} GET direct/missing/upgrade/target/denied/compat/full={calls}", file=out)


compare_offline()
