"""Keep functional failures separate from the integrity gate for experimental builds."""
import json
import os
import re
import sys
from pathlib import Path
from statistics import median
from startup_evidence import BASE, verified_labels, CONTROL12, pair_for_revision
import proof13


def read(name):
    file = Path(name)
    return file.read_text() if file.is_file() else ""


IMMEDIATE = {"none:false","off:false","srt:false","ass:false"}
COMPLETE = IMMEDIATE | {"original","none:true","off:true","srt:true","ass:true","srt:true:hw","srt:true:gpu"}
RECOVERY = {"screenLocal","screenRemote","screenRedirect","screenTorrent",
            "tierLocal","tierRemote","tierRedirect","tierTorrent","tierSaved","tierEac3"}


def startup(rows, revision, pair=None):
    base = CONTROL12 if revision != CONTROL12 and any(row.get("revision")==CONTROL12 for row in rows) else BASE
    if pair: base = pair.revision
    expected = {(sha, mode, n) for sha in (base, revision) for mode in ("cold", "warm") for n in range(1,21)}
    failed = []
    for row in rows:
        if row.get("scenario") != "hls" or row.get("metric") != "checkpoint2600" or row.get("environment") != "arm64-translated-api36":
            failed.append("invalid scenario")
            continue
        key = (row.get("revision"),row.get("mode"),row.get("attempt"))
        if key not in expected:
            failed.append("duplicate/unknown")
            continue
        expected.remove(key)
        if type(row.get("ms")) is not int or row["ms"] <= 0:
            failed.append(f"{key[0][:8]} {key[1]} timeout {key[2]}")
    return failed + [f"startup missing {sha[:8]} {mode} {attempt}" for sha,mode,attempt in sorted(expected)]


DIRECT_CONTROL = "screenDirectLocal"
FORCED_CONTROL = "tierForcedLocal"


def recover(line, separate=False):
    row = dict(re.findall(r"(\w+)=([^ ]+)",line))
    try:
        name = line.split()[1]
        target = int(row["target"])
        finish = {"tierRemote":251000, "tierLocal":1433000, "tierSaved":target+62000,
                  "tierEac3":309000}.get(name,547000)
        if separate and name in (DIRECT_CONTROL, FORCED_CONTROL):
            finish = 309000
        if not (abs(int(row["seek"])-target) <= 2000 and int(row["position"]) >= finish and
                row["missing"] == row["stalls"] == "0" and int(row["tookMs"]) >= int(row["avMs"]) > 0 and
                (name != "tierLocal" or row["crossed"] == "true")):
            return False
        if separate and line.startswith("DIRECT "):
            return (name in RECOVERY | {DIRECT_CONTROL} and row["engine"] == "ExoPlayer" and
                    row["linked"] == "false" and row["reason"] == "none" and
                    row["errorMs"] == row["switchMs"] == "-1")
        return ((name in RECOVERY or (separate and name == FORCED_CONTROL)) and
                line.startswith("PASS ") and row["engine"] == "Libmpv" and row["linked"] == "true" and
                re.search(r" reason=Media3 400[1345] ",line) is not None and int(row["errorMs"]) >= 0 and
                int(row["avMs"]) > int(row["switchMs"]) >= 0)
    except (ValueError,KeyError,IndexError):
        return False


def hevc_recovery_phases(lines):
    """Measure only complete natural recoveries, once per scenario."""
    phases = []
    for name in sorted(RECOVERY):
        rows = [line for line in lines if line.split()[1:2] == [name]]
        if len(rows) != 1 or not rows[0].startswith("PASS ") or not recover(rows[0], separate=True):
            continue
        row = dict(re.findall(r"(\w+)=([^ ]+)", rows[0]))
        error, switch, av = (int(row[key]) for key in ("errorMs", "switchMs", "avMs"))
        if error <= switch:
            phases.append((error, switch - error, av - switch, av))
    return len(phases), tuple(median(values) for values in zip(*phases))


def matrix(lines):
    failed = []
    for i in range(1,11):
        wanted = COMPLETE if i <= 3 else IMMEDIATE
        cells = [line.split() for line in lines if line.startswith(str(i)+" ")]
        passed = {r[1] for r in cells if len(r)==3 and r[2]=="PASS"}
        if len(cells)!=len(wanted) or passed!=wanted:
            failed.append(f"round {i} {sorted(wanted-passed)}")
        print(f"::notice title=MPV round {i}::{len(passed & wanted)}/{len(wanted)} failed {sorted(wanted-passed)}")
    if sum(len(COMPLETE if i <= 3 else IMMEDIATE) for i in range(1,11)) != len(lines):
        failed.append("unexpected MPV count")
    return failed


def signed(revision, digest=None, pair=None):
    failures = []
    raw = read("startup.jsonl")
    try:
        rows = verified_labels([json.loads(line) for line in raw.splitlines()], read("startup-samples.txt").splitlines())
        failures.extend(startup(rows, revision, pair))
        failures.extend(proof13.trace(rows,read("startup-samples.txt").splitlines(),revision,pair))
    except (ValueError, TypeError, AttributeError, KeyError):
        failures.append("invalid startup report")
    codecs = read("codec-results.txt").splitlines()
    for route in ("file-", "range-"):
        for clip in ("avc","hevc","main10","eac3"):
            name = route + clip
            cells = [line for line in codecs if line.split()[1:2] == [name]]
            if len(cells)==1 and cells[0].startswith("FAIL ") and clip=="main10" and re.search(r"error at \d+ Media3 400[1345]",cells[0]):
                print(f"::notice title=Isolated decoder failure::{cells[0]}")
            elif len(cells)!=1 or not re.match(r"PASS \S+ seek=\d+ end=\d+ frames=[1-9]\d* audio=[1-9]\d*",cells[0]):
                failures.append(name)
    if len(codecs)!=8: failures.append("codec-results count")
    for line in codecs:
        if line.startswith("PASS "):
            row=proof13.fields(line)
            if not (proof13.numeric(row,"seek",245000) and int(row["seek"])<=249000 and
                    proof13.numeric(row,"end",307000)):
                failures.append("codec timing "+line.split()[1])
    immediate = read("immediate-results.txt").splitlines()
    for mode in ("None","Off","Srt","Ass"):
        for n in range(1,11):
            label = f"{n} PASS mpv{mode}" + ("Long" if n==1 else "") + " "
            if sum(line.startswith(label) and line.endswith("leaks=false stalls=0") for line in immediate)!=1:
                failures.append("mpv"+mode+str(n))
    if len(immediate)!=40:
        failures.append("signed count")
    lines = read("integrated-results.txt").splitlines()
    separate = pair is not None and pair.candidate >= 18
    routes = RECOVERY | {DIRECT_CONTROL, FORCED_CONTROL} if separate else RECOVERY
    for name in sorted(routes):
        cells = [line for line in lines if line.split()[1:2] == [name]]
        if len(cells)!=1 or not recover(cells[0], separate):
            failures.append(name + (" direct only" if any(c.startswith("DIRECT ") for c in cells) else ""))
    for name in ("roundHls","roundDash","roundLive","roundProgressive","roundIncident","roundLate"):
        if sum(line == f"PASS {name} transitions=2 audio=true video=true injected={str(name in ('roundIncident','roundLate')).lower()}" for line in lines)!=1:
            failures.append(name)
    for paused in ("true","false"):
        if sum(bool(re.fullmatch(fr"PASS caption paused={paused} first=\d+ position=\d+ cleared=true audio=\d+",line)) for line in lines)!=1:
            failures.append("caption "+paused)
    live = read("live-results.txt").splitlines()
    for case in ("manifestBrief","manifestDown","manifestTwice","manifestDash"):
        if sum(f"Live {case}::PASS " in line for line in live)!=1:
            failures.append(case)
    transport = read("transport-results.txt")
    for label in ("Fixed engine UI","Manual engine UI","Native playback","RTSP playback"):
        if not re.search(re.escape(label)+r"::[^\n]*?PASS ",transport):
            failures.append(label)
    if "FAIL" in transport or any(line.startswith("FAIL") for line in lines):
        failures.append("functional failure")
    try:
        current = revision != CONTROL12 and any(CONTROL12 in line for line in raw.splitlines())
        if pair is not None:
            current = True
            if not digest: failures.append("missing candidate APK")
            failures.extend(proof13.installed(read, revision, digest, pair))
        elif current:
            failures.extend(proof13.installed(read,revision,digest))
        failures.extend(proof13.validate(read,routes,current))
        if separate:
            failures.extend(proof13.check_codecs(read,routes))
            direct = sum(1 for line in lines if line.startswith("DIRECT ") and line.split()[1] in RECOVERY)
            recovered = sum(1 for line in lines if line.startswith("PASS ") and line.split()[1] in RECOVERY)
            print(f"::notice title=HEVC routes::Natural paths: {direct} direct, {recovered} recovered. "
                  "Direct Main and forced Main 10 controls checked separately.")
            count, phases = hevc_recovery_phases(lines)
            if count:
                print(f"::notice title=HEVC recovery medians::n={count} detection={phases[0]}ms "
                      f"handoff={phases[1]}ms MPV-to-AV={phases[2]}ms total={phases[3]}ms")
            if pair.candidate >= 22 and count != recovered:
                failures.append("inconsistent HEVC phase timestamps")
    except (ValueError, IndexError, KeyError, TypeError):
        failures.append("malformed raw evidence")
    return failures


def offline_valid(pair, paired, queue):
    # Timeouts, absent transfers and a stale local copy must all fail independently.
    headers = [line for line in paired if line.startswith("app=")]
    if len(headers) != 3:
        return False
    digest = re.search(r" media=([a-f0-9]{64}) ", headers[0])
    if not digest or headers != [
        f"app={pair.package(control)} transfer={load} media={digest[1]} start=247000 reached=True completed={load}"
        for control, load in ((True, False), (False, False), (False, True))
    ]:
        return False
    expected = [line for line in queue if line.startswith("expected ")]
    if len(expected) != 1:
        return False
    calls = "direct/missing/upgrade/target=[1, 1, 1, 1]"
    if pair.candidate >= 27:
        calls = "direct/missing/upgrade/target/denied=[1, 1, 1, 2, 2]"
        if "queue end=denied state=Failed bytes=1200000" not in queue:
            return False
    if pair.candidate >= 28:
        calls = "direct/missing/upgrade/target/denied/compat/full=[1, 1, 1, 3, 2, 1, 3]"
    match = re.fullmatch(
        r"expected bytes=([1-9]\d*) sha=([a-f0-9]{64}) GET " + re.escape(calls),
        expected[0],
    )
    if not match:
        return False
    size, sha = match.groups()
    if pair.candidate >= 28 and (
            f"queue end=compat state=Completed bytes={size}" not in queue or f"queue compat sha={sha}" not in queue):
        return False
    return (
        f"offline state=Completed bytes={size}" in paired
        and "queue end=missing state=Failed bytes=0" in queue
        and f"queue end=upgrade state=Completed bytes={size}" in queue
        and "PASS queue" in queue and f"saved bytes={size} sha={sha}" in queue
        and not any(line.startswith("FAIL") for line in queue + paired)
        and any(int(m[1]) >= 3000 for line in queue if (m := re.fullmatch(r"PASS saved position=(\d+)", line)))
    )


def review():
    mode = sys.argv[1]
    if mode == "manifest":
        xml = (Path(os.environ["RUNNER_TEMP"]) / "manifest.txt").read_text()
        nodes = [block for block in re.split(r"(?m)^\s*E: ", xml) if "PlaybackFixtureActivity" in block]
        assert len(nodes) == 1
        for key in ("exported", "enabled"):
            assert re.search(r"android:" + key + r"\(.*?\)=\(type 0x12\)0x0\b", nodes[0])
        print("::notice title=CI component::Disabled, non-exported")
        return
    apk = Path(os.environ.get("RUNNER_TEMP","."))/(os.environ.get("OPTIMIZED_APK","candidate")+".apk")
    import hashlib
    digest = hashlib.sha256(apk.read_bytes()).hexdigest() if apk.is_file() else None
    if mode == "mpv":
        failures = matrix(read("matrix-results").splitlines())
    else:
        revision = sys.argv[2] if len(sys.argv) > 2 else os.environ["GITHUB_SHA"]
        failures = signed(revision, digest, pair_for_revision(revision) if mode == "arm64" else None)
    if mode == "arm64":
        pair = pair_for_revision(revision)
        if pair.candidate >= 26 and not offline_valid(
            pair, read("paired-vod-samples.txt").splitlines(), read("offline-results.txt").splitlines()
        ):
            failures.append("missing or incomplete offline redirect and local playback")
        Path("acceptance.json").write_text(json.dumps({"failed":failures,
            "state":"failed" if failures else "passed measured cases",
            "physical":"not executed"}, indent=2))
    result = "INCOMPLETE / FAILED " + str(failures) if failures else "PASS measured cases only"
    print(f"::{'warning' if failures else 'notice'} title=Technical acceptance {mode}::{result}")
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
        print(f"**{mode}** {result}. Experimental build. Physical validation outstanding.", file=summary)


if __name__ == "__main__":
    review()
