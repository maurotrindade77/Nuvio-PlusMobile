"""Reproduce the two playback measurements on the published packages in a fresh Actions AVD."""
import os
import runpy
import subprocess
import time
from pathlib import Path
from http.server import ThreadingHTTPServer
from threading import Thread

root = Path(os.environ["RUNNER_TEMP"])
scripts = Path(__file__).parent
assert os.environ["GITHUB_ACTIONS"] == "true"
candidate = os.environ["TRIAL_PACKAGE"]
control = "com.nuvio.plus.performance.beta11"
output = root / "arm64-http-settings"
output.mkdir(exist_ok=True)
scenario = runpy.run_path(str(scripts / "beta12-scenarios.py"))
adb = scenario["adb"]
assert adb("get-serialno").startswith(b"emulator-")
failed = []
for package, filename, digest in [
    (candidate, "candidate.apk", "5c228b7f3a09025e3121587a331f2470c6b8dca2e4a155a5bf57243a4addbe54"),
    (control, "control.apk", "35bc30121a09bbe31ed084e7196a99a9197f22eea5c37633e94666c8a4be74c5"),
]:
    adb("install", "--no-streaming", str(root / filename))
    path = adb("shell", "pm", "path", package).decode().strip().removeprefix("package:")
    assert adb("shell", "sha256sum", path).decode().split()[0] == digest
    print(f"::notice title=Installed::{package} {digest}")
    adb("root")
    ui = scenario["ui"]
    ui["seed_guest"].__globals__["PACKAGE"] = package
    ui["seed_guest"]()
    time.sleep(4)
    if os.getenv("CAPTURE_HISTORY") == "true":
        assert package == candidate
        with ThreadingHTTPServer(("127.0.0.1", 18192), scenario["Addon"]) as server:
            server.history_check = True
            Thread(target=server.serve_forever, daemon=True).start()
            try:
                scenario["configure"](True)
                scenario["two_histories"]()
            finally:
                server.shutdown()
        raise SystemExit(0)
    if os.getenv("CAPTURE_RATINGS") == "true":
        assert package == candidate
        with ThreadingHTTPServer(("127.0.0.1", 18192), scenario["Addon"]) as server:
            Thread(target=server.serve_forever, daemon=True).start()
            try:
                scenario["configure"](True)
                for series in (52814, 84773):
                    scenario["series"](series)
                    assert (output / f"series-{series}-full.png").is_file()
                scenario["localized_tv"](server)
            finally:
                server.shutdown()
        raise SystemExit(0)
    adb("shell", "am", "force-stop", package)
    adb("root")
    adb("shell", "pm", "enable", package + "/com.nuvio.app.features.player.PlaybackFixtureActivity")
    downloads = f"/data/user/0/{package}/files/downloads"
    uid = int(adb("shell", "stat", "-c", "%u", f"/data/user/0/{package}"))
    assert uid >= 10000
    adb("shell", "mkdir", "-p", downloads)
    subprocess.run(["adb", "push", root / "nuvio-hls/main10.mkv", downloads + "/main10.mkv"], check=True, timeout=180)
    adb("shell", f"chown -R {uid}:{uid} {downloads} && restorecon -R {downloads}")

ui["seed_guest"].__globals__["PACKAGE"] = candidate
service = ThreadingHTTPServer(("127.0.0.1", 18192), scenario["Addon"])
Thread(target=service.serve_forever, daemon=True).start()
try:
    scenario["configure"](True)
    scenario["tv"](graceful=True)
    scenario["history"]()
except Exception as error:
    failed.append("channel " + type(error).__name__)
finally:
    scenario["configure"](False)
    service.shutdown()

# configure(False) restores the normal shell. Only the CI emulator can start the private fixture.
adb("root")
adb("wait-for-device")
for package in (control, candidate):
    os.environ["TRIAL_PACKAGE"] = package
    media = runpy.run_path(str(scripts / "verify-playback-media.py"))
    try:
        result = media["exercise"]("screenLocal")
        lines = (root / "recovery-samples.txt").read_text().splitlines()
        samples = [line for line in lines if line.startswith("sample screenLocal ")]
        print(f"::notice title={package}::{result} {samples[-1]}")
        if not result.startswith("PASS "):
            failed.append(package)
    except Exception as error:
        failed.append(package + " " + type(error).__name__)
    finally:
        for name in ("recovery", "display"):
            path = root / (name + "-samples.txt")
            if path.exists():
                path.rename(output / (package.split(".")[-1] + "-" + path.name))
if failed:
    raise RuntimeError(str(failed))
