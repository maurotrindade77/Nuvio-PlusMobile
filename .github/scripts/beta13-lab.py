"""Only the two verified packages and the workflow's disposable test AVD."""
import hashlib
import json
import os
import runpy
import subprocess
import time
from pathlib import Path

root = Path(os.environ["RUNNER_TEMP"])
out = root/"audit"
scripts = Path(__file__).resolve().parent
fixture = root/"nuvio-hls"
suite = os.environ["SUITE"]
if suite=="tail":
    suite="long"
assert os.environ.get("GITHUB_ACTIONS") == "true"
assert suite in ("long","avc","markers","torrent","subtitles","ui","cost","history","back","complete","home","rapid","kill","meter","persistence")
packages = {i:f"com.nuvio.plus.performance.beta{i}" for i in (12,13)}


def tool(name):
    return runpy.run_path(str(scripts/(name+".py")))


ui = tool("verify-playback-http-settings")
adb = ui["adb"]
assert adb("get-serialno").startswith(b"emulator-")
assert b"1" in (adb("shell","getprop","ro.boot.qemu")+adb("shell","getprop","ro.kernel.qemu"))
adb("root")
if (root/"probe.apk").exists():
    adb("logcat","-G","16M")
    subprocess.run(["adb","install","-g",root/"probe.apk"],check=True,timeout=180)
    adb("shell","cmd","media_session","volume","--stream","3","--set","13")
with (out/"device.txt").open("wb") as report:
    for args in ["getprop ro.product.cpu.abilist","getprop ro.build.version.sdk","getconf PAGE_SIZE",
                 "getprop ro.dalvik.vm.native.bridge","dumpsys thermalservice | head -15"]:
        report.write(adb("shell",args))


def install(i):
    pkg = packages[i]
    apk = root/f"beta{i}.apk"
    subprocess.run(["adb","install","--no-streaming",apk],check=True,timeout=180)
    path = adb("shell","pm","path",pkg).decode().strip().removeprefix("package:")
    actual = adb("shell","sha256sum",path).decode().split()[0]
    assert actual == hashlib.sha256(apk.read_bytes()).hexdigest()
    print("Installed",pkg,actual)
    folder=f"/data/user/0/{pkg}"
    if i==13 and suite!="cost":
        adb("shell",f"mkdir -p {folder}/no_backup && touch {folder}/no_backup/usage-trace-enabled && chown -R $(stat -c %u {folder}):$(stat -c %u {folder}) {folder}/no_backup && restorecon -R {folder}/no_backup")
    os.environ["TRIAL_PACKAGE"]=pkg
    tool("verify-playback-http-settings")["seed_guest"]()
    time.sleep(4)
    adb("root")
    adb("shell","am","force-stop",pkg)
    uid = int(adb("shell","stat","-c","%u",folder))
    assert uid>=10000
    if suite in ("long","avc","markers","torrent","subtitles","cost"):
        adb("shell","pm","enable",pkg+"/com.nuvio.app.features.player.PlaybackFixtureActivity")
        dest=folder+"/files/downloads"
        adb("shell","mkdir","-p",dest)
        if suite in ("markers","torrent","subtitles","cost"): return
        movie = "low.mkv" if suite=="long" else "long-avc.mkv"
        subprocess.run(["adb","push",fixture/movie,dest+"/"+movie],check=True,timeout=240)
        adb("shell",f"chown -R {uid}:{uid} {dest} && restorecon -R {dest}")
        assert adb("shell","sha256sum",dest+"/"+movie).decode().split()[0] == hashlib.sha256((fixture/movie).read_bytes()).hexdigest()


for i in ((13,) if os.environ["SUITE"]=="tail" or suite in ("ui","avc","meter","markers","persistence","torrent","subtitles") else (12,13)):
    install(i)
os.environ["TRIAL_PACKAGE"]=packages[13]
runpy.run_path(str(scripts/("beta13-cost.py" if suite=="cost" else "beta13-routes.py" if suite in ("torrent","subtitles") else "beta13-movie.py" if suite in ("avc","long","markers") else "beta13-app.py")),init_globals={
    name:globals()[name] for name in ("root","out","scripts","fixture","suite","packages","tool","adb")
})
