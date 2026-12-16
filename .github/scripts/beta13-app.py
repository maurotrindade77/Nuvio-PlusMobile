"""Controlled origins for black-box playback and consumption comparisons on API 36."""
from collections import Counter
from http.server import ThreadingHTTPServer
from threading import Lock, Thread
from urllib.parse import urlsplit, unquote
from pathlib import Path
import json
import os
import re
import time
import subprocess

assert suite in ("ui","history","back","complete","home","rapid","kill","meter","persistence")
lock = Lock()
written = []
request_no = 0
problems = []
sequence = "ABCDEFGHIJKBABCDEFGHIJKLE"
original = tool("beta12-scenarios")
if suite=="ui":
    for key,color in (("a","orange"),("b","teal")):
        subprocess.run(["ffmpeg","-v","error","-f","lavfi","-i",f"color={color}:s=96x64",
                        "-vf","drawbox=x=18:y=12:w=60:h=40:color=white:t=5",
                        "-frames:v","1","-threads","1",fixture/f"{key}.png"],check=True)


def ms():
    return time.monotonic_ns()//1000000


def write(name,row):
    with (out/name).open("a") as stream:
        print(json.dumps(row,ensure_ascii=False),file=stream)


class Lab(original["Addon"]):
    def do_GET(self):
        global request_no
        path = unquote(urlsplit(self.path).path)
        match = re.fullmatch(r"/media/(\d+)/(\d+)/(vod\d*\.(?:ts|m3u8))",path)
        if match:
            beta,step,name=match.groups()
            data=(fixture/name).read_bytes()
            playlist=name.endswith("m3u8")
            mime="application/vnd.apple.mpegurl" if playlist else "video/mp2t"
            byte_range=self.headers.get("Range","")
            partial = re.fullmatch(r"bytes=(\d+)-(\d*)",byte_range)
            size = len(data)
            if partial:
                start=int(partial[1])
                data=data[start:int(partial[2])+1 if partial[2] else None]
            with lock:
                request_no+=1
                req=request_no
            row=dict(request=req,beta=int(beta),step=int(step),segment=name,begin=ms(),A=len(data),B=0,
                     cancelled=False,range=partial[0] if partial else None)
            try:
                self.send_response(206 if partial else 200)
                self.send_header("X-Nuvio-Sample",str(req))
                self.send_header("Content-Type",mime)
                self.send_header("Content-Length",str(len(data)))
                if partial:
                    self.send_header("Content-Range",f"bytes {start}-{start+len(data)-1}/{size}")
                self.end_headers()
                for offset in range(0,len(data),16384):
                    chunk=data[offset:offset+16384]
                    self.wfile.write(chunk)
                    row["B"]+=len(chunk)
                    if suite=="kill" and not playlist: time.sleep(.038)
            except (BrokenPipeError,ConnectionResetError,ConnectionAbortedError):
                row["cancelled"]=True
            finally:
                with lock:
                    row["end"]=ms()
                    written.append(row)
                    write("server.jsonl",row)
            return
        if path.startswith("/logo/"):
            if path.endswith("bad.png"): return self.send_error(404)
            name="a" if path.endswith("a.png") else "b"
            return self.send((fixture/f"{name}.png").read_bytes(),"image/png")
        if "/catalog/tv/" in path:
            origin=path[1]
            before=ms()
            with lock:
                write("catalog.jsonl",dict(origin=origin,skip="skip=" in path,sports="Esportes" in path,t=before))
            if self.server.fail_b and origin=="b":
                return self.send_error(503)
            rows=[]
            for i,letter in enumerate("ACEGIK" if origin=="a" else "BDFHJL"):
                row=dict(id="station"+str(i),type="tv",name="Channel "+letter)
                if suite=="ui":
                    if i<4: row["logo"]=f"http://10.0.2.2:18192/logo/{origin}.png"
                    if i==1: row.update(logo="http://10.0.2.2:18192/logo/bad.png",poster=row["logo"])
                    if i==0: row["behaviorHints"]=dict(defaultVideoId="videoY")
                rows.append(row)
            m=re.search(r"skip=(\d+)",path)
            skip=int(m[1]) if m else 0
            if suite=="ui" and "Esportes" in path:
                rows = rows[:2] if skip in (0,2) else rows[2:3] if skip==4 else []
            elif skip: rows=[]
            return self.send(json.dumps(dict(metas=rows)).encode(),"application/json")
        if "/stream/tv/" in path:
            with lock:
                step=self.server.step
                beta=self.server.beta
                write("resolutions.jsonl",dict(step=step,beta=beta,origin=path[1],videoY="videoY" in path,t=ms()))
            data=dict(streams=[dict(name="Watch live",title="Local TV",
                       url=f"http://10.0.2.2:18192/media/{beta}/{step}/vod.m3u8")])
            return self.send(json.dumps(data).encode(),"application/json")
        return super().do_GET()


def ledger():
    try:
        result=json.loads(adb("shell","cat",folder+"/no_backup/mobile-usage.json"))
        profile=next((p for p in result.get("profiles",{}).values() if p.get("history")), {})
        items=profile.get("history",[])
        last=items[0] if items else {}
        total=sum(day.get("Canais",{}).get("rx",0) for day in profile.get("days",{}).values())
        return dict(seq=result.get("sequence"),history="".join(v["title"][-1] for v in items),
                    recent="".join(v["title"][-1] for v in profile.get("recent",[])),
                    title=last.get("title","")[-1:],source=last.get("source",""),
                    visit=last.get("session"),watched=last.get("watched",0),E=last.get("volume",{}).get("rx"),
                    total=total,active=bool(result.get("openOwners")),partial=profile.get("interrupted",False))
    except (ValueError,subprocess.SubprocessError):
        return {}


def trace():
    raw=adb("logcat","-d","-v","raw","-s","NuvioUsage:I","*:S").decode().splitlines()
    return [line for line in raw if re.fullmatch(r"t=\d+ (body|commit|readback|end|rating|progress) [a-zA-Z0-9.:= -]+",line)]


def snapshot(label):
    time.sleep(1.2)
    ui["capture"](out,label+".png")


def click(label,scroll=False):
    sc["click"](label,scroll)


def begin(letter,pt=False):
    click("Channel "+letter,True)
    click("Watch live")


def restart():
    adb("shell","am","force-stop",pkg)
    ui["launch"]()


def back_to_tv(pt=False):
    for attempt in range(5):
        nodes=ui["screen"]()
        if ui["has"](nodes,"Canais" if pt else "Channels"): return True
        if ui["has"](nodes,"Got it"): ui["tap"](nodes,"Got it")
        else: adb("shell","input","keyevent","BACK")
        time.sleep(.6)
    return False


def locales():
    adb("shell","am","force-stop",pkg)
    pref=folder+"/shared_prefs/nuvio_theme_settings.xml"
    uid=int(adb("shell","stat","-c","%u",folder))
    assert uid>=10000
    payload=b'<map><string name="selected_app_language">pt-BR</string></map>'
    adb("shell","-T",f"cat > {pref} && chown {uid}:{uid} {pref} && chmod 600 {pref} && restorecon {pref}",data=payload)
    adb("shell","cmd","locale","set-app-locales",pkg,"--user","0","--locales","pt-BR")


def portuguese():
    locales()
    server.fail_b=True
    restart()
    click("Tv Ao Vivo")
    ui["wait_for"]("catalog",lambda n: ui["has"](n,"Channel A"))
    click("Favorito · Channel A")
    snapshot("canais")
    click("Favoritos")
    page=ui["wait_for"]("only starred channels",lambda n: ui["has"](n,"Channel A") and not ui["has"](n,"Channel C"))
    snapshot("favoritos")
    assert not (out/"resolutions.jsonl").exists()
    begin("A",True)
    time.sleep(10)
    snapshot("player")
    back_to_tv(True)
    server.fail_b=False
    restart()
    click("Tv Ao Vivo")
    click("Recentes")
    ui["wait_for"]("recent",lambda n:ui["has"](n,"Limpar") and ui["has"](n,"Channel A"))
    snapshot("recentes")
    resolution=json.loads((out/"resolutions.jsonl").read_text().splitlines()[0])
    stored=adb("shell","cat",folder+"/no_backup/mobile-usage.json").decode()
    write("checks.jsonl",dict(video=resolution["videoY"],identity='"station0"' in stored,
                              private_url="http" in stored,ledger=ledger()))
    if not resolution["videoY"] or not ledger().get("recent") or "http" in stored:
        problems.append("channel identity")
    click("Canais")
    click("Todos ▾")
    ui["wait_for"]("origin picker",lambda n:ui["has"](n,"Studio B"))
    snapshot("origens")
    click("Studio B")
    click("Categoria ▾")
    click("Esportes")
    for step in range(3):
        time.sleep(1)
        snapshot("pagina-"+str(step))
        click("Mais · Studio B · TV",True)
    nodes=ui["screen"]()
    if not ui["has"](nodes,"Channel F"): problems.append("duplicate page did not advance")
    for size,scale in (("600x1335","1.0"),("675x1440","1.3"),("773x1520","1.5"),("1440x720","1.0"),("1600x2100","1.0")):
        adb("shell","wm","size",size)
        adb("shell","settings","put","system","font_scale",scale)
        time.sleep(2)
        snapshot(f"tv-{size}-{scale}")


def panel():
    adb("shell","wm","size","720x1440")
    adb("shell","settings","put","system","font_scale","1.0")
    restart()
    click("Perfil")
    click("Rede",True)
    snapshot("rede")
    click("Consumo de internet")
    for title,tag in [("Aplicativo neste celular","app"),("Reproduções deste perfil","perfil")]:
        click(title)
        for name,code in [("12 meses","movel"),("Este ano","ano"),("Semana","semana")]:
            click(name)
            time.sleep(.7)
            snapshot(tag+"-"+code)
    click("Channel A",True)
    adb("shell","input","swipe","360","1150","360","450","500")
    time.sleep(1)
    snapshot("expandido")


def compare():
    adb("shell","wm","size","720x2520")
    expected=""
    for index,letter in enumerate(sequence,1):
        server.step=index
        if index==1 or suite in ("history","kill","back","complete"):
            restart()
            click("Live TV")
        current=ledger()
        before=ms()
        begin(letter)
        if suite=="kill":
            time.sleep((.3,1.75,3.2,5.7,8.5)[(index-1)%5])
        elif suite=="complete":
            # Wait for the last actual HLS body and its eligible client reads.
            # For the uninstrumented control only the server can be observed.
            until=time.monotonic()+35
            while time.monotonic()<until:
                with lock:
                    ids={r["request"] for r in written if r["step"]==index and r["beta"]==beta}
                if len(ids)>=21:
                    if beta==12: break
                    completed={int(m[1]) for x in trace() if (m:=re.search(r" body .* request=(\d+)",x))}
                    if ids<=completed: break
                time.sleep(.3)
            else: problems.append(f"{beta} incomplete source {index}")
        else: time.sleep(3 if suite=="rapid" else 7)
        checkpoint=ledger()
        action=ms()
        if suite=="kill":
            adb("shell","am","force-stop",pkg)
        elif suite in ("history","home"):
            adb("shell","input","keyevent","HOME")
        else: adb("shell","input","keyevent","BACK")
        immediate=ledger()
        if suite=="history": time.sleep(6)
        elif suite=="home":
            time.sleep(6)
            ui["launch"]()
        if suite not in ("history","kill"):
            if not back_to_tv():
                problems.append(f"{beta} step {index} navigation")
                restart()
                click("Live TV")
            if beta==13:
                deadline=time.monotonic()+9
                while time.monotonic()<deadline:
                    if any(" end " in x for x in trace()) and not ledger().get("active"): break
                    time.sleep(.35)
        final=ledger()
        if suite=="complete":
            adb("shell","am","force-stop",pkg)
        if suite in ("back","kill","complete"):
            ui["launch"]()
            time.sleep(2)
        reopened=ledger()
        with lock:
            bodies=[r for r in written if r["step"]==index and r["beta"]==beta]
        ids={r["request"] for r in bodies}
        lines=trace() if beta==13 else []
        eligible=[line for line in lines if " body " in line and int(re.search(r"request=(\d+)",line)[1]) in ids]
        seen=[int(re.search(r"request=(\d+)",line)[1]) for line in eligible]
        c=sum(int(re.search(r" C=(\d+)",line)[1]) for line in eligible) if eligible else None
        d=max((int(re.search(r" D=(\d+)",line)[1]) for line in eligible),default=None)
        observed_d=max((int(m[1]) for x in lines if (m:=re.search(r" D=(\d+)",x))),default=None)
        expected=(letter+expected.replace(letter,""))[:10]
        order=final.get("history")==final.get("recent")==expected
        amount=final.get("total",0)-current.get("total",0)
        row=dict(beta=beta,step=index,letter=letter,begin=before,action=action,checkpoint=checkpoint,
                 immediate=immediate,final=final,reopened=reopened,A=sum(x["A"] for x in bodies),
                 B=sum(x["B"] for x in bodies),C=c,D=d,observedD=observed_d,credited=amount,order=order,
                 closed=any(" end " in x for x in lines) if beta==13 else None,
                 exact_ids=set(seen)==ids and len(seen)==len(ids),n=len(bodies),observed=ms())
        write("sessions.jsonl",row)
        print("Sample",beta,index,letter,final.get("recent"),row["B"],c,d,final.get("E"))
        if suite=="complete" and (reopened.get("history")!=expected or reopened.get("recent")!=expected
                or reopened.get("total")!=final.get("total") or (beta==13 and row["A"]!=row["C"])):
            problems.append(f"{beta} persistence {index}")
        if suite!="kill":
            if not order or final.get("source")!=("Studio A" if letter in "ACEGIK" else "Studio B"):
                problems.append(f"{beta} ordering {index}")
            if final.get("E")!=amount: problems.append(f"{beta} sum {index}")
            if beta==13 and (not eligible or c!=d or d!=amount or reopened.get("E")!=amount or
                             (suite in ("back","complete") and (final.get("active") or not row["closed"])) or not row["exact_ids"]):
                problems.append(f"trace {index}")
        elif reopened.get("total",0)<checkpoint.get("total",0):
            problems.append(f"{beta} lost committed bytes at {index}")
        if beta==13:
            (out/f"trace-{index}.txt").write_text("\n".join(lines))
            adb("logcat","-c")
    restart()
    click("Live TV")
    click("Recent")
    snapshot(f"recent-{beta}")


def persistence():
    # Keep both providers clear of the floating navigation overlay.
    adb("shell","wm","size","720x2520")
    path=folder+"/no_backup/mobile-usage.json"
    def read():
        return json.loads(adb("shell","cat",path))
    def inspect(label):
        data=read()
        p=next((p for p in data.get("profiles",{}).values() if p.get("stars") or p.get("days") or p.get("recent")), {})
        result=dict(step=label,sequence=data.get("sequence"),stars=len(p.get("stars",[])),recent=len(p.get("recent",[])),
                    history=len(p.get("history",[])),days=len(p.get("days",{})),
                    rx=sum(d.get("Canais",{}).get("rx",0) for d in p.get("days",{}).values()),
                    app=sum(d.get("rx",0) for d in data.get("app",{}).values()))
        write("persistence.jsonl",result)
        print(result)
        return result
    def show():
        restart()
        click("Profile")
        click("Network",True)
        click("Consumo de internet")
    def confirm(name):
        click(name,True)
        click("Confirmar")
        time.sleep(1)
    restart()
    click("Live TV")
    click("Favorite · Channel A")
    begin("A")
    time.sleep(8)
    back_to_tv()
    time.sleep(2)
    adb("shell","am","force-stop",pkg)
    before=inspect("before")
    assert before["stars"]==before["recent"]==before["history"]==1 and before["rx"]>0
    # Reopen legacy bytes (before beta.13 no generation or open-owner field).
    legacy=read()
    for key in ("sequence","openOwners","undated"): legacy.pop(key,None)
    adb("shell","-T",f"cat > {path}",data=json.dumps(legacy).encode())
    ui["launch"]()
    time.sleep(5)
    adb("shell","am","force-stop",pkg)
    migrated=inspect("legacy")
    assert migrated["sequence"]>0 and migrated["rx"]==before["rx"]
    # A directory with a child at .new prevents creation even if AtomicFile retries.
    # This is an I/O error on the private file only. It does not fill the AVD.
    adb("shell",f"mkdir {path}.new && touch {path}.new/occupied")
    try:
        ui["launch"]()
        click("Live TV")
        server.step=2
        adb("logcat","-c")
        begin("B")
        time.sleep(10)
        snapshot("io-failure-playing")
        assert any(" body " in line for line in trace())
        blocked=inspect("write-blocked")
        assert migrated["sequence"]==blocked["sequence"] and migrated["rx"]==blocked["rx"]
    finally:
        adb("shell",f"rm -f {path}.new/occupied && rmdir {path}.new")
    time.sleep(4)
    back_to_tv()
    time.sleep(2)
    repaired=inspect("write-restored")
    assert repaired["rx"]>before["rx"] and repaired["recent"]==repaired["history"]==2
    # Simulate partial replacement following a committed write.
    adb("shell","am","force-stop",pkg)
    adb("shell",f"echo '{{' > {path}.new")
    ui["launch"]()
    time.sleep(5)
    assert inspect("after-partial")["rx"]==repaired["rx"]
    show()
    confirm("Limpar os dez itens deste perfil")
    cleaned=inspect("clear-history")
    assert cleaned["history"]==0 and cleaned["recent"]==2 and cleaned["rx"]==repaired["rx"]
    confirm("Reiniciar a medição do aplicativo em todos os perfis")
    assert inspect("clear-app")["rx"]==repaired["rx"]
    confirm("Apagar o consumo deste perfil")
    item=inspect("clear-profile")
    assert item["stars"]==1 and item["recent"]==2 and item["rx"]==0
    restart()
    click("Live TV")
    click("Recent")
    click("Clear")
    modal=ui["wait_for"]("confirmation",lambda n:ui["has"](n,"Clear recent channels?"))
    ui["tap"](modal,"Clear",last=True)
    time.sleep(2)
    item=inspect("clear-recent")
    assert item["stars"]==1 and item["recent"]==0
    click("Favorites")
    snapshot("remaining-favorite")


def meter():
    for i,state in enumerate(("active","inactive","inactive","active"),1):
        server.step=i
        adb("shell","am","force-stop",pkg)
        flag=folder+"/no_backup/usage-test-paused"
        adb("shell",("touch " if state=="inactive" else "rm -f ")+flag)
        ui["launch"]()
        adb("logcat","-c")
        start=ms()
        click("Live TV")
        ui["wait_for"]("first list",lambda n:ui["has"](n,"Channel A"))
        loaded=ms()
        begin("A")
        time.sleep(12)
        memory=adb("shell","dumpsys","meminfo",pkg).decode()
        pss=re.search(r"TOTAL PSS:\s+(\d+)",memory)
        back_to_tv()
        events=trace()
        writes=[int(re.search(r"bytes=(\d+)",line)[1]) for line in events if " commit " in line]
        write("meter.jsonl",dict(i=i,state=state,listMs=loaded-start,pss=int(pss[1]) if pss else None,
                                  writes=len(writes),bytes=sum(writes)))
    adb("shell","rm","-f",flag)


with ThreadingHTTPServer(("127.0.0.1",18192),Lab) as server:
    server.step=1
    server.fail_b=False
    Thread(target=server.serve_forever,daemon=True).start()
    for beta in ((13,) if suite in ("ui","meter","persistence") else (12,13)):
        server.beta=beta
        pkg=packages[beta]
        folder=f"/data/user/0/{pkg}"
        os.environ["TRIAL_PACKAGE"]=pkg
        sc=tool("beta12-scenarios")
        ui=sc["ui"]
        module=sc["series"].__globals__
        module["samples"]=original["samples"]
        module["has"]=lambda nodes,label: ui["has"](nodes,label) or (
            re.fullmatch(r"[0-9]+\.[0-9]+",label) and ui["has"](nodes,label.replace(".",",")))
        sc["configure"](True)
        adb("root")
        adb("reverse","tcp:18192","tcp:18192")
        adb("logcat","-c")
        sc["shot"].__globals__["output"]=out
        checks = [portuguese,panel,lambda:sc["series"](52814),lambda:sc["series"](84773)] if suite=="ui" else [dict(meter=meter,persistence=persistence).get(suite,compare)]
        for check in checks:
            try:
                check()
            except Exception as exc:
                import traceback
                traceback.print_exc(limit=4)
                problems.append(f"{beta} {check.__name__} {type(exc).__name__}")
                snapshot("incomplete-"+str(beta)+"-"+str(len(problems)))
        if beta==13:
            (out/"app-trace.txt").write_text("\n".join(trace()))
        adb("shell","am","force-stop",pkg)
    server.shutdown()
(out/"status.json").write_text(json.dumps(dict(suite=suite,failures=problems)))
if problems: raise RuntimeError(problems)
