"""Paired screen playback of one installed file per AVD, including output capture."""
from array import array
import json
import math
import os
import re
import subprocess
import threading
import time

scenario = "tierLocal" if suite=="long" else "avcLocal"
errors = []


def probe_start(folder):
    if not (root/"probe.apk").exists(): return
    adb("shell","am","force-stop","com.nuvio.ci.marker")
    adb("shell","am","start","-W","-n","com.nuvio.ci.marker/.Probe")
    a=time.monotonic_ns()//1000000
    up=float(adb("shell","cat","/proc/uptime").decode().split()[0])*1000
    b=time.monotonic_ns()//1000000
    (folder/"offset.txt").write_text(f"{a} {up} {b}")


def probe_result(folder):
    rows=[]
    if not (folder/"offset.txt").exists(): return rows
    start=time.monotonic_ns()//1000000
    uptime=float(adb("shell","cat","/proc/uptime").decode().split()[0])*1000
    end=time.monotonic_ns()//1000000
    (folder/"last-offset.txt").write_text(f"{start} {uptime} {end}")
    a,up,b=map(float,(folder/"offset.txt").read_text().split())
    offset=(a+b)/2-up
    logs=adb("logcat","-d","-v","raw","-s","MarkerProbe:I","*:S").decode().splitlines()
    for line in logs:
        if re.fullmatch(r"\d+ \d+ \d+",line):
            t,lo,hi=map(int,line.split())
            rows.append([round(t+offset),lo,hi])
        elif line.startswith("unavailable"): print(line)
    (folder/"output.csv").write_text("".join(f"{t},{lo},{hi}\n" for t,lo,hi in rows))
    adb("shell","am","force-stop","com.nuvio.ci.marker")
    return rows

def monitor(folder, pkg, stop):
    # Sample the audio sink independently from the app. Store only 50ms RMS levels.
    try:
        process = subprocess.Popen(["parec","-d","lab.monitor","--latency-msec=50","--format=s16le","--rate=8000","--channels=1"],
                                   stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    except OSError:
        return
    try:
        with (folder/"audio.csv").open("w") as output:
            while not stop.is_set():
                raw = process.stdout.read(800)
                if not raw: break
                values = array("h",raw)
                rms = math.sqrt(sum(v*v for v in values)/len(values))
                edges = sum(a < 0 <= b for a,b in zip(values,values[1:]))
                print(time.monotonic_ns()//1000000,round(rms,2),edges,file=output,sep=",")
    finally:
        process.terminate()
        process.wait(timeout=5)


def sample(folder, pkg, stop):
    with (folder/"resources.jsonl").open("w") as report:
        while not stop.wait(30):
            try:
                memory = adb("shell","dumpsys","meminfo",pkg).decode()
                pss = re.search(r"TOTAL PSS:\s+(\d+)",memory)
                fields = adb("shell", f"cat /proc/$(pidof -s {pkg})/stat").decode().rsplit(")",1)[1].split()
                io = adb("shell", f"cat /proc/$(pidof -s {pkg})/io").decode()
                event = dict(t=time.monotonic_ns()//1000000, ticks=int(fields[11])+int(fields[12]),
                             pss=int(pss[1]) if pss else None, writes=re.findall(r"^write_bytes: (\d+)",io,re.M))
                print(json.dumps(event),file=report,flush=True)
            except Exception as error:
                print(type(error).__name__,"resource sample missing")


def terminal(folder,stop):
    # A few final screenshots alongside Android uptime and actual UI surface state.
    threshold = 1429000 if suite=="long" else 1395000
    n = 0
    while not stop.wait(.8):
        try:
            lines = adb("logcat","-d","-v","raw","-s","NuvioFixture:W","*:S").decode()
            if not any(int(p)>=threshold for p in re.findall(r"position=(\d+)",lines)):
                continue
            for n in range(14):
                if stop.is_set(): return
                stamp = time.monotonic_ns()//1000000
                (folder/f"last-{stamp}.png").write_bytes(adb("exec-out","screencap","-p"))
                if stop.wait(.25): return
            return
        except Exception:
            return


if suite=="markers":
    runpy = __import__("runpy")
    runpy.run_path(str(scripts/"beta13-markers.py"),init_globals={name:globals()[name] for name in (
        "out","fixture","monitor","adb","tool","packages","probe_start","probe_result")})
    raise SystemExit(0)

for index,beta in enumerate((12,13,13,12) if os.environ["SUITE"]=="long" else (13,),1):
    pkg = packages[beta]
    folder = out/f"{index}-beta{beta}"
    folder.mkdir()
    os.environ["TRIAL_PACKAGE"] = pkg
    media = tool("verify-playback-media")
    for old in packages.values():
        if os.environ["SUITE"]=="long" or old==pkg: adb("shell","am","force-stop",old)
    stop = threading.Event()
    workers = [threading.Thread(target=fn,args=(folder,pkg,stop),daemon=True) for fn in (sample,monitor)]
    # Avoid polling logcat for the full 24 minutes just to find the final 5 seconds.
    def near_end():
        if not stop.wait(1410 if suite=="long" else 1370):
            terminal(folder,stop)
    workers.append(threading.Thread(target=near_end,daemon=True))
    for worker in workers: worker.start()
    try:
        start = time.monotonic_ns()//1000000
        probe_start(folder)
        result = media["exercise"](scenario)
        probe_result(folder)
        print("Result",index,beta,result)
        (folder/"summary.txt").write_text(f"{start} {time.monotonic_ns()//1000000}\n{result}\n")
        if not (result.startswith("PASS ") or suite=="avc" and result.startswith("DIRECT ")):
            errors.append(f"{index} beta{beta}: {result[:80]}")
        raw = adb("logcat","-d","-v","threadtime","-v","monotonic","-s","NuvioFixture:W","*:S").decode()
        (folder/"timed.txt").write_text(raw)
    except Exception as exc:
        import traceback
        traceback.print_exc(limit=3)
        errors.append(f"{index} {type(exc).__name__}")
    finally:
        stop.set()
        for worker in workers: worker.join(2)
        for file in ("display-samples.txt","recovery-samples.txt"):
            if (root/file).exists(): (root/file).rename(folder/file)
        adb("shell","am","force-stop",pkg)
if errors:
    raise RuntimeError(str(errors))
