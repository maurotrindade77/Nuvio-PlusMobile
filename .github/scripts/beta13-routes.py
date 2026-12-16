"""Re-run private torrent accounting or challenge the visual oracle with altered tracks."""
import json
import re
import runpy
import subprocess
import time
from pathlib import Path

pkg=packages[13]
directory="/data/user/0/"+pkg
uid=int(adb("shell","stat","-c","%u",directory))
dest=directory+"/files/downloads"
media=tool("verify-playback-media")


def load(path,name):
    adb("push",str(path),dest+"/"+name)
    adb("shell",f"chown {uid}:{uid} {dest}/{name} && restorecon {dest}/{name}")


def usage():
    raw=json.loads(adb("shell","cat",directory+"/no_backup/mobile-usage.json"))
    rows=[v for p in raw.get("profiles",{}).values() for v in p.get("history",[]) if v["kind"]=="Filmes"]
    if len(rows)!=1: return {}
    return dict(seq=raw["sequence"],watched=rows[0].get("watched"),volume=rows[0].get("volume"),active=bool(raw.get("openOwners")))


def torrent():
    media["serve"]()
    subprocess.run(["python3",scripts/"prepare-private-torrent.py",fixture,"tier"],check=True)
    load(fixture/"episodes.torrent","episodes.torrent")
    result=media["exercise"]("tierTorrent")
    samples=root/"recovery-samples.txt"
    samples.rename(out/samples.name)
    readings=[]
    for line in (out/samples.name).read_text().splitlines():
        if not line.startswith("p2p "): continue
        readings.append(dict(re.findall(r"(\w+)=(\S+)",line)))
    # Sample the engine directly. The fixture only logs P2P after 4 s,
    # whereas player polling resets its sample clock every 3.5 s.
    numeric=("elapsedMs","generation","payloadDown","activeTorrents","activeStreams",
             "verified","delivered","fileBytes","memUsed","memHits","upBps")
    engine=[]
    for line in adb("logcat","-d","-v","raw","-s","NuvioP2PDiag:I","*:S").decode().splitlines():
        if line.startswith("sample "):
            values={k:int(v) for k,v in re.findall(r"(\w+)=(-?\d+)",line) if k in numeric}
            if "payloadDown" in values: engine.append(values)
    (out/"engine.jsonl").write_text("".join(json.dumps(row)+"\n" for row in engine))
    initial=usage()
    adb("shell","input","keyevent","BACK")
    deadline=time.monotonic()+12
    while time.monotonic()<deadline:
        if usage() and not usage()["active"]: break
        time.sleep(.5)
    final=usage()
    adb("shell","am","force-stop",pkg)
    media["ui"]["launch"]()
    time.sleep(5)
    reopened=usage()
    report=dict(result=result,initial=initial,final=final,reopened=reopened,
                engineCount=len(engine),lastEngine=engine[-1:],samples=len(readings),first=readings[:1],last=readings[-1:],requests=media["counts"]["seed"])
    (out/"verdict.json").write_text(json.dumps(report))
    print(report)
    assert result.startswith("PASS ") and readings
    assert all(v["index"]=="1" for v in readings)
    assert len(engine)>3
    # At engine creation both route counts are zero. Only a strictly empty
    # prefix can precede the single active stream, never a shared interval.
    first=next(i for i,v in enumerate(engine) if v["activeStreams"]==v["activeTorrents"]==1)
    assert all(v["activeStreams"]==v["activeTorrents"]==v["payloadDown"]==v["delivered"]==0
               for v in engine[:first])
    assert all(v["activeStreams"]==v["activeTorrents"]==1 for v in engine[first:])
    assert all(a["payloadDown"]<=b["payloadDown"] for a,b in zip(engine,engine[1:]))
    assert {str(v["generation"]) for v in engine}=={v["generation"] for v in readings}
    assert len(set(v["generation"] for v in readings))==1
    assert final["volume"]==reopened["volume"] and not final["active"]
    assert final["volume"]["rx"]==engine[-1]["payloadDown"]
    assert final["volume"]["tx"]==0 and not any(v["upBps"] for v in engine)


def subtitles():
    oracle=tool("subtitle_samples")
    base=Path("testFixtures/subtitles")
    load(fixture/"sustained.mp4","sustained.mp4")
    ass=(base/"styled.ass").read_text()
    srt=(base/"captions.srt").read_text()
    cases=[
        ("none","None",ass,srt),("off","Off",ass,srt),("expected","Ass",ass,srt),
        ("invisible","Ass",ass.replace("02.00","22.00").replace("18.00","30.00"),srt),
        ("wrong","Srt",ass,srt),("persistent","Ass",ass.replace("18.00","29.00"),srt),
        ("late","Ass",ass.replace("02.00","05.00"),srt),
        ("missing","Srt",ass,srt.replace("First caption",""))]
    failures=[]
    for name,variant,track,other in cases:
        folder=out/name
        folder.mkdir()
        adb("shell","am","force-stop",pkg)
        for file,data in (("styled.ass",track),("captions.srt",other)):
            (fixture/file).write_text(data)
            load(fixture/file,file)
        media["ui"]["launch"]()
        time.sleep(2)
        adb("logcat","-c")
        adb("shell","am","start","-W","-n",pkg+"/com.nuvio.app.features.player.PlaybackFixtureActivity",
            "--es","scenario","mpv"+variant+"Long")
        deadline=time.monotonic()+36
        shots={}
        while len(shots)<4 and time.monotonic()<deadline:
            for line in media["events"]():
                m=re.fullmatch(r"visual mpv\w+ target=(\d+) position=(\d+) .*",line)
                if m and int(m[1]) not in shots:
                    shots[int(m[1])]=line
                    (folder/(m[1]+".png")).write_bytes(adb("exec-out","screencap","-p"))
            time.sleep(.1)
        values=[oracle["yellow"](folder/f"{t}.png")[0] for t in oracle["TIMES"] if t in shots]
        detected=oracle["valid"](values)
        report=dict(positions=shots,counts=values,visibleAndRemoved=detected)
        (folder/"verdict.json").write_text(json.dumps(report))
        print(name,report)
        if len(shots)!=4 or detected!=(name=="expected"): failures.append(name)
        if name in ("wrong","missing") and ("expected=true" in shots.get(3100,""))!=(name=="wrong"):
            failures.append(name+" SRT")
    if failures: raise RuntimeError(failures)


if suite=="torrent": torrent()
elif suite=="subtitles": subtitles()
else: raise ValueError()
