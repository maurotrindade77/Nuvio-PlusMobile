"""Independent screen/audio controls. Only generated media, no microphone or guest audio recording."""
import hashlib
import json
import re
import subprocess
import threading
import time


def ms():
    return time.monotonic_ns()//1000000


def render(mode,folder):
    # The final 1.5 s switch to a green centre and a distinct 880 Hz output.
    # A fourth control keeps the imagery still while MPV's playback clock advances.
    src="testsrc2=s=640x360:r=24:d=21"
    if mode=="freeze":
        src="color=c=blue:s=640x360:r=24:d=21"
    audio=r"aevalsrc=0.25*sin(2*PI*if(lt(t\,19.5)\,440\,880)*t):s=48000:d="
    audio+="18" if mode=="short" else "21"
    args=[] if mode=="freeze" else ["-vf","drawbox=x=100:y=50:w=440:h=260:color=lime:t=fill:enable='gte(t,19.5)'"]
    clip=fixture/(mode+".mp4")
    subprocess.run(["ffmpeg","-v","error","-f","lavfi","-i",src,"-f","lavfi","-i",audio,*args,
                    "-c:v","libx264","-threads","2","-preset","veryfast","-c:a","aac",clip],check=True)
    (folder/"source.json").write_bytes(subprocess.check_output(["ffprobe","-v","error","-show_entries",
        "stream=codec_name,duration,nb_frames","-of","json",clip]))
    return clip


pkg=packages[13]
folder0="/data/user/0/"+pkg
dest=folder0+"/files/downloads/sustained.mp4"
uid=int(adb("shell","stat","-c","%u",folder0))
ui=tool("verify-playback-http-settings")
media=tool("verify-playback-media")
failures=[]
for mode in ("full","short","cut","freeze"):
    folder=out/mode
    folder.mkdir()
    clip=render(mode,folder)
    adb("shell","am","force-stop",pkg)
    adb("push",str(clip),dest)
    adb("shell",f"chown -R {uid}:{uid} {folder0}/files/downloads && restorecon -R {folder0}/files/downloads")
    probe_start(folder)
    ui["launch"]()
    time.sleep(3)
    adb("logcat","-c")
    stop=threading.Event()
    worker=threading.Thread(target=monitor,args=(folder,pkg,stop),daemon=True)
    worker.start()
    frames=[]
    times={}
    try:
        adb("shell","am","start","-W","-n",pkg+"/com.nuvio.app.features.player.PlaybackFixtureActivity",
            "--es","scenario","mpvNoneLong")
        deadline=ms()+34000
        while ms()<deadline:
            lines=media["events"]()
            for line in lines:
                m=re.fullmatch(r"visual mpvNone target=(\d+) position=(\d+) .*",line)
                if m and m[1] not in times: times[m[1]]=(ms(),int(m[2]))
            if "18700" in times:
                if mode=="cut" and "mute" not in times:
                    # Fault injection happens outside the player on the sink input.
                    adb("shell","cmd","media_session","volume","--stream","3","--set","0")
                    active=subprocess.check_output(["pactl","list","short","sink-inputs"]).decode()
                    for line in active.splitlines():
                        subprocess.run(["pactl","set-sink-input-mute",line.split()[0],"1"],check=True)
                    times["mute"]=ms()
                if ms()-times["18700"][0]>3500: break
            if "6500" in times and (len(frames)<3 or "18700" in times):
                start=ms()
                (folder/f"{start}.png").write_bytes(adb("exec-out","screencap","-p"))
                frames.append((start,ms()))
            time.sleep(.12)
    finally:
        stop.set()
        worker.join(3)
        adb("shell","am","force-stop",pkg)
    if mode=="cut": adb("shell","cmd","media_session","volume","--stream","3","--set","13")
    probe=probe_result(folder)
    green=[]
    hashes=set()
    for a,b in frames:
        rgb=subprocess.check_output(["ffmpeg","-v","error","-i",folder/f"{a}.png","-vf",
            "crop=iw/4:ih/8,scale=16:8","-pix_fmt","rgb24","-f","rawvideo","-"])
        if sum(rgb[1::3])>128*180 and sum(rgb[0::3])<128*65:
            green.append((a,b))
        hashes.add(hashlib.sha256(rgb).hexdigest())
    audio=[tuple(map(float,line.split(","))) for line in (folder/"audio.csv").read_text().splitlines()]
    low=[t for t,v,z in audio if v>50 and 19<=z<=25]
    high=[t for t,v,z in audio if v>50 and 40<=z<=48]
    detector="pulse"
    inside=[t for t,lo,hi in probe if lo>=50 and lo>4*hi]
    if len(inside)>50:
        detector="Android Visualizer"
        low=inside
        high=[t for t,lo,hi in probe if hi>=50 and hi>4*lo]
    overlap=sum(any(a<=t<=b for t in high) for a,b in green)
    ok=bool(len(low)>50 and "18700" in times)
    if mode=="freeze": ok=ok and len(hashes)==1 and not green and len(high)>8
    elif mode=="full": ok=ok and len(high)>8 and overlap>=1
    else: ok=ok and bool(green) and not high and low[-1]<green[0][0]
    result=dict(mode=mode,detector=detector,frames=frames,green=green,distinct=len(hashes),milestones=times,low=len(low),
        last440=max(low,default=None),high=len(high),last880=max(high,default=None),overlap=overlap,ok=ok)
    (folder/"verdict.json").write_text(json.dumps(result))
    print(result)
    if not ok: failures.append(mode)
if failures: raise RuntimeError(failures)
