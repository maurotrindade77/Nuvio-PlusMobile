"""Cross-check the raw files in an ARM64 measurement bundle. No trusted PASS prefix."""
import re
import math
from startup_evidence import BASE, CONTROL12, Comparison

TRANSFERS = ("roundHls","roundDash","roundLive","roundProgressive","roundIncident","roundLate")


def fields(line):
    return dict(re.findall(r"(\w+)=([^ ]+)",line))


def numeric(row, key, minimum=0):
    try:
        if type(row[key]) is bool: return False
        value = float(row[key])
        return math.isfinite(value) and value >= minimum
    except (KeyError, TypeError, ValueError):
        return False


def trace(rows, raw, revision, pair=None):
    failed = []
    current = any(row.get("revision") == CONTROL12 for row in rows) and revision != CONTROL12
    reference = pair.revision if pair else CONTROL12 if current else BASE
    lower = 12 if current else 11
    if len(rows) != 80 or len(raw) != 80:
        failed.append("startup-samples count")
    for index, row in enumerate(rows):
        cycle, slot = divmod(index,4)
        control = slot in (0,3)
        mode = "cold" if cycle%2 == 0 else "warm"
        attempt = (cycle//2)*2 + (1 if slot < 2 else 2)
        sha = reference if control else revision
        name = f"{sha[:8]} {mode} {attempt}"
        if (row.get("revision"),row.get("mode"),row.get("attempt")) != (sha,mode,attempt):
            failed.append("startup order " + name)
        for metric in ("firstFrame","firstAudio","cpu"):
            if not numeric(row,metric) or (metric != "cpu" and row[metric] > row.get("ms",0)):
                failed.append(metric + " " + name)
        if index >= len(raw):
            continue
        data = raw[index].split()
        expected = [pair.package(control) if pair else f"com.nuvio.plus.performance.beta{lower if control else lower+1}",
                    str(cycle),str(mode=="cold"),str(row.get("ms")),str(row.get("cpu"))]
        if len(data) != 8 or data[:5] != expected or not all(v.isdecimal() and int(v)>0 for v in data[5:]):
            failed.append("startup-samples " + name)
    return failed


def live_valid(line, case):
    values = fields(line.partition(" {")[0])
    if not all(numeric(values,k,1) for k in ("attempts","errors","frames","audio")):
        return False
    n = {"manifestBrief":0, "manifestDown":1, "manifestTwice":2, "manifestDash":1}[case]
    if int(values["attempts"]) != 1+n or values.get("reloads") != str(n):
        return False
    if case == "manifestBrief":
        return "terminalCodes=[]" in line and "'404':" in line
    if case == "manifestDown":
        return "'410':" in line and "2004" in line
    periods = re.findall(r"(\d+)=ms=(\d+) video=(\d+) audio=(\d+)",line)
    return (int(values["frames"]) > n and int(values["audio"]) > n and len(periods)==n and
            all(int(attempt)==i and int(ms)>=60000 and int(video)>0 and int(audio)>0
                for i,(attempt,ms,video,audio) in enumerate(periods,2)))


def check_codecs(read, routes):
    """A real direct control and a fault-injected recovery are independently mandatory."""
    raw = read("recovery-samples.txt").splitlines()
    results = read("integrated-results.txt").splitlines()
    failures = []
    for name in sorted(routes):
        forced = name == "tierForcedLocal"
        injected = [s for s in raw if s.startswith(f"injected {name} ")]
        if bool(injected) != forced or any(s != f"injected {name} unavailable-hevc" for s in injected):
            failures.append("injection "+name)
        reports = [fields(s) for s in raw if s.startswith(f"codec {name} ")]
        if len(reports) != 1:
            failures.append("codec count "+name)
            continue
        info = reports[0]
        control = name == "screenDirectLocal"
        direct = any(s.startswith(f"DIRECT {name} ") for s in results)
        if (info.get("profile") != ("1" if control else "2") or info.get("level") != "150"
                or info.get("tier") != ("L" if name.startswith("tier") else "H")):
            failures.append("profile "+name)
        if direct:
            if info.get("error") != "null" or info.get("action") != "PLAYING":
                failures.append("direct codec "+name)
        elif forced:
            if info.get("error") not in ("4001","4003","4004","4005") or info.get("action") != "EXHAUSTED":
                failures.append("forced recovery "+name)
        elif info.get("support") == "3" and info.get("action") != "EXHAUSTED":
            failures.append("redundant fallback "+name)
    return failures


def direct_valid(name, samples, result, rows):
    if any(s.startswith((f"origin {name} ", f"linked {name} ")) for s in samples):
        return False
    if samples.count(result) != 1 or any(r.get("engine") != "ExoPlayer" for r in rows):
        return False
    evidence = fields(result)
    if name!="tierSaved" and evidence.get("target")!=("0" if name=="tierLocal" else "247000"):
        return False
    # Buffering before the initial seek is not proof of output. Require advancing
    # decoder counters, a seek match and an exact, ordered terminal observation.
    start = next((i for i,r in enumerate(rows) if r.get("position")==evidence.get("seek") and
                  numeric(r,"audio") and numeric(r,"video")),None)
    if start is None or len(rows)-start < 2:
        return False
    active = rows[start:]
    if any(not all(numeric(r,k) for k in ("t","position","audio","video")) for r in active):
        return False
    for a,b in zip(active,active[1:]):
        if not 0 < int(b["t"])-int(a["t"]) <= 10000 or any(int(b[k])<=int(a[k]) for k in ("audio","video","position")):
            return False
    return (active[-1]["position"]==evidence.get("position") and active[-1]["t"]==evidence.get("tookMs")
            and samples.index(result)>max(i for i,s in enumerate(samples) if s.startswith(f"sample {name} "))
            and (name!="tierLocal" or any(s.startswith("eof ") and "ended=true" in s for s in samples)))


def recovery_valid(name, samples, result):
    rows = [fields(line) for line in samples if line.startswith(f"sample {name} ")]
    if not rows or rows[0].get("engine") not in ("ExoPlayer","Libmpv"):
        return False
    if result.startswith("DIRECT "):
        return direct_valid(name, samples, result, rows)
    origins = [line for line in samples if line.startswith(f"origin {name} ")]
    links = [line for line in samples if line.startswith(f"linked {name} t=")]
    tier = "L150" if name.startswith("tier") else "H150"
    if len(origins)!=1 or tier not in origins[0] or origins[0].split()[2:4]!=["Media3",result.partition("reason=Media3 ")[2].split(" ")[0]]:
        return False
    if len(links)!=1 or not numeric(fields(links[0]),"t") or not (
        samples.index(origins[0])<samples.index(links[0]) and int(fields(links[0])["t"])<=int(fields(result)["tookMs"])):
        return False
    if samples.count(result)!=1 or samples.index(result)<=samples.index(links[0]):
        return False
    mpv = [row for row in rows if row.get("engine")=="Libmpv"]
    while mpv and not numeric(mpv[0],"audio"):
        mpv.pop(0)
    if len(mpv)<2 or any(not all(numeric(r,k) for k in ("position","audio","video","t")) for r in mpv):
        return False
    for a,b in zip(mpv,mpv[1:]):
        if not 0 < int(b["t"])-int(a["t"]) <= 10000:
            return False
        if any(int(b[k])<=int(a[k]) for k in ("audio","position","video")):
            return False
    evidence = fields(result)
    if name!="tierSaved" and evidence.get("target")!=("0" if name=="tierLocal" else "247000"):
        return False
    if not any(r["position"]==evidence.get("seek") for r in rows):
        return False
    if mpv[-1]["position"]!=evidence.get("position") or mpv[-1]["t"]!=evidence.get("tookMs"):
        return False
    if name=="tierLocal" and not any(line.startswith("eof ") and "ended=true" in line for line in samples):
        return False
    return True


def display_valid(name, lines):
    relevant = [x.split() for x in lines if x.startswith(name+" ")]
    if any(len(x)!=5 or not re.fullmatch("[0-9a-f]{64}",x[2]) or not x[1].isdigit() or not 0<=int(x[3])<=int(x[4])<=255 for x in relevant):
        return False
    unique = {x[2] for x in relevant if int(x[4])-int(x[3])>40}
    return (len(unique)>=2 and all(int(y[1])>int(x[1]) for x,y in zip(relevant,relevant[1:])))


def transfers_valid(name, lines):
    rows = [fields(line) for line in lines if line.startswith(f"transfer {name} ")]
    if [r.get("step") for r in rows] != ["0","1","2"]:
        return False
    if [r.get("engine") for r in rows] != ["ExoPlayer","Libmpv","ExoPlayer"]:
        return False
    return (all(numeric(r,"progress",1) for r in rows[1 if name=="roundLate" else 0:]) and
            (name!="roundIncident" or numeric(rows[1],"progress",15000)) and
            (name!="roundLate" or numeric(rows[2],"progress",60000)))


def validate(read, recovery, require_ass):
    failures = []
    samples = read("recovery-samples.txt").splitlines()
    displays = read("display-samples.txt").splitlines()
    integrated = read("integrated-results.txt").splitlines()
    transfers = read("transfer-samples.txt").splitlines()
    for name in sorted(recovery):
        match = [line for line in integrated if line.split()[1:2] == [name]]
        if len(match)!=1 or not recovery_valid(name, samples, match[0]):
            failures.append("recovery-samples "+name)
        if not display_valid(name, displays):
            failures.append("display-samples "+name)
    for name in TRANSFERS:
        if not transfers_valid(name, transfers):
            failures.append("transfer-samples "+name)
    for line in read("immediate-results.txt").splitlines():
        row = fields(line)
        if "mpvSrt" in line and not (numeric(row,"first",1500) and int(row["first"])<5000
                                     and numeric(row,"delta") and int(row["delta"])<=500):
            failures.append("SRT "+line.split()[0])
        if not all(numeric(row,k,60000 if "Long" in line else 4000) for k in ("position","audio","elapsed")):
            failures.append("MPV time "+line[:18])
    if require_ass and read("subtitle-results.txt").strip() != "PASS ASS visible and removed":
        failures.append("ASS visual")
    for case in ("manifestBrief","manifestDown","manifestTwice","manifestDash"):
        rows = [line for line in read("live-results.txt").splitlines() if f"Live {case}::PASS " in line]
        if len(rows)!=1 or not live_valid(rows[0],case):
            failures.append("live evidence "+case)
    return failures

CONTROL_DIGEST = "5c228b7f3a09025e3121587a331f2470c6b8dca2e4a155a5bf57243a4addbe54"


def installed(read, revision, expected_digest=None, pair=Comparison(12, 13, CONTROL12, CONTROL_DIGEST)):
    failures=[]
    identities = [row.split() for row in read("package-samples.txt").splitlines()]
    if (len(identities)!=2 or identities[0]!=[pair.package(True),pair.digest,pair.revision]
            or len(identities[1])!=3 or identities[1][0]!=pair.package(False)
            or not re.fullmatch("[0-9a-f]{64}",identities[1][1]) or identities[1][1]==pair.digest
            or expected_digest and identities[1][1]!=expected_digest or identities[1][2]!=revision):
        failures.append("package-samples identity")
    historical = read("codec-reference-results.txt").splitlines()
    for route in ("file-main10","range-main10"):
        group = [line for line in historical if f"Original beta.{pair.control} {route}::" in line]
        if len(group)!=1 or not re.fullmatch(
            rf"(FAIL {route} error at \d+ Media3 400[1345] .*H150.*|PASS {route} seek=\d+ end=\d+ frames=[1-9]\d* audio=[1-9]\d* .*)",
            group[0].rsplit("::",1)[-1]):
            failures.append(f"control beta.{pair.control} "+route)
    return failures
