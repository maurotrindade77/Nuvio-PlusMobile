"""Repeat the signed ABBA checkpoint with separate process I/O and GC reporting."""
import json
import re
import subprocess
import time

subprocess.run(["bash",scripts/"prepare-test-emulator-tls.sh"],check=True)
media=tool("verify-playback-media")
media["serve"]()
for port in ("tcp:18080","tcp:18443"):
    adb("reverse",port,port)


def stats(pid):
    io=adb("shell",f"cat /proc/{pid}/io").decode()
    return {k:int(v) for k,v in re.findall(r"^(wchar|syscw|write_bytes): (\d+)",io,re.M)}


def pidof(pkg):
    return int(adb("shell","pidof","-s",pkg))


def measure(i,j,beta):
    pkg=packages[beta]
    cold=i%2==0
    if cold: adb("shell","am","force-stop",pkg)
    adb("shell","am","start","-W","-n",pkg+"/com.nuvio.app.launcher.AppIconDefault")
    time.sleep(1)
    adb("logcat","-c")
    pid=pidof(pkg)
    before=stats(pid)
    adb("shell","am","start","-W","-n",pkg+"/com.nuvio.app.features.player.PlaybackFixtureActivity",
        "--es","scenario","formats")
    stop=time.monotonic()+15
    times=None
    while time.monotonic()<stop:
        logs=" ".join(media["events"]())
        times=re.search(r"format=0 position=(\d+) elapsed=(\d+) frameMs=(\d+) audioMs=(\d+)",logs)
        if times or "FAIL" in logs: break
        time.sleep(.25)
    after=stats(pid)
    assert pidof(pkg)==pid
    events=adb("logcat","-d","--pid",str(pid),"-v","raw").decode(errors="replace")
    adb("shell","input","keyevent","BACK")
    return dict(beta=beta,cold=cold,attempt=2*(i//2)+1+(j>=2),sameProcess=pid==previous.get(pkg),
                checkpoint=list(map(int,times.groups())) if times else None,
                io={k:after[k]-v for k,v in before.items()},observedGC=len(re.findall(r"GC freed ",events)),
                gcPauseMessages=len(re.findall(r"Waiting for a blocking GC",events))),pid


previous={}
failures=0
with (out/"io.jsonl").open("w") as report:
    for i in range(20):
        for j,beta in enumerate((12,13,13,12)):
            row,pid=measure(i,j,beta)
            previous[packages[beta]]=pid
            if row["checkpoint"] is None or row["cold"]==row["sameProcess"]: failures+=1
            print(json.dumps(row),file=report,flush=True)
            if failures>=4: raise RuntimeError("incomplete checkpoints")
assert not failures
