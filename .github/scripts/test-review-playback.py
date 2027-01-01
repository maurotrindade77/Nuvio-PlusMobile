"""Standalone CI regression checks. Historical codecs are a different metric."""
import runpy
from pathlib import Path
from startup_evidence import verified_labels, CANDIDATE, OLD_LABEL

tools = runpy.run_path(str(Path(__file__).with_name("review-playback.py")))
revision = "c"*40
records = [dict(revision=sha, scenario="hls", metric="checkpoint2600", mode=mode, attempt=n,
                ms=3500,environment="arm64-translated-api36")
           for sha in (tools["BASE"],revision) for mode in ("cold","warm") for n in range(1,21)]
controls = ["Original beta.9 file-main10::FAIL","Original beta.9 range-main10::FAIL"]
assert all("FAIL" in line for line in controls)
check = tools["startup"]
assert not check(records,revision)
archive = []
samples = []
for i in range(20):
    for slot, beta in enumerate((11, 12, 12, 11)):
        archive.append(dict(records[0], revision=OLD_LABEL if beta == 11 else CANDIDATE,
                            mode="cold" if i % 2 == 0 else "warm", cpu=None,
                            attempt=2 * (i // 2) + (1 if slot < 2 else 2)))
        samples.append(f"com.nuvio.plus.performance.beta{beta} {i} {i % 2 == 0} 3500 None 100 200 300")
assert not check(verified_labels(archive, samples), CANDIDATE)
assert check(archive, CANDIDATE)
for bad in (samples[:-1], samples[::-1], [samples[0].replace("beta11", "beta10")] + samples[1:],
            samples[:-1] + [samples[-1].replace("3500", "3600")]):
    try:
        verified_labels(archive, bad)
    except ValueError:
        continue
    raise AssertionError("Invalid package evidence accepted")
for bad in (records[:-1],records+[records[-1]],records[:-1]+[{}],records[:-1]+[dict(records[-1],ms=None)],
            records[:-1]+[dict(records[-1],scenario="codec")],records[:-1]+[dict(records[0])]):
    assert check(bad,revision)
good = ("PASS screenLocal engine=Libmpv linked=true seek=247002 position=547210 missing=0 stalls=0 "
        "crossed=false target=247000 reason=Media3 4003 errorMs=700 switchMs=1300 avMs=4450 tookMs=310000")
assert tools["recover"](good)
for before,after in (("PASS","DIRECT"),("linked=true","linked=false"),("247002","0"),("4003","1002"),
                     ("avMs=4450",""),("missing=0","missing=2"),("Libmpv","ExoPlayer")):
    assert not tools["recover"](good.replace(before,after))
print("Historical controls isolated; invalid, missing, duplicate, timed-out and direct-only cases rejected")

# Synthetic evidence with no existing failures, including the otherwise rare
# case of continuous audio and video at the final L150 checkpoint.
import json
from proof13 import TRANSFERS, CONTROL12, CONTROL_DIGEST
MODES = ("None", "Off", "Srt", "Ass")

def complete():
    data = {}
    rows, raw = [], []
    for i in range(20):
        for j, beta in enumerate((12,13,13,12)):
            rows.append(json.dumps(dict(records[0], revision=CONTROL12 if beta==12 else revision,
                mode="warm" if i%2 else "cold",attempt=2*(i//2)+1+(j>=2), firstAudio=600,firstFrame=400,cpu=22)))
            raw.append(f"com.nuvio.plus.performance.beta{beta} {i} {i%2==0} 3500 22 20000 23000 123000")
    data["package-samples.txt"]=[f"com.nuvio.plus.performance.beta12 {CONTROL_DIGEST} {CONTROL12}",
                                 f"com.nuvio.plus.performance.beta13 {'d'*64} {revision}"]
    data["codec-reference-results.txt"]=[f"::notice title=Original beta.12 {route}::FAIL {route} error at 0 Media3 4003 hvc1.2.4.H150.90"
                                         for route in ("file-main10","range-main10")]
    data["startup.jsonl"] = rows
    data["startup-samples.txt"] = raw
    data["subtitle-results.txt"] = ["PASS ASS visible and removed"]
    data["codec-results.txt"] = [f"PASS {route}-{clip} seek=247005 end=307100 frames=1450 audio=2800 dropped=0"
                                  for route in ("range","file") for clip in ("avc","hevc","eac3","main10")]
    data["immediate-results.txt"] = [f"{i} PASS mpv{mode}{'Long' if i==1 else ''} elapsed=63000 first=2200 delta=20 audio=61100 position=61110 leaks=false stalls=0"
                                     for i in range(1,11) for mode in MODES]
    lines, raw, displays, transfers = [], [], [], []
    for name in tools["RECOVERY"]:
        target = 0 if name=="tierLocal" else 247000
        position = 1434000 if not target else 548000
        took = position-target+3000
        result = (f"PASS {name} engine=Libmpv linked=true seek={target} position={position} missing=0 stalls=0 "
                  f"crossed=true target={target} reason=Media3 4003 errorMs=400 switchMs=1100 avMs=3110 tookMs={took}")
        lines.append(result)
        tier = "L150" if name.startswith("tier") else "H150"
        raw.extend([f"origin {name} Media3 4003 {tier}",f"linked {name} t=2000"])
        for n in range(0,position-target,4000):
            raw.append(f"sample {name} engine=Libmpv t={n+3000} position={target+n} video={n} audio={target+n}")
        raw.extend([f"sample {name} engine=Libmpv t={took} position={position} video={position} audio={position}",result])
        displays.extend([f"{name} 12000 {'a'*64} 0 255",f"{name} 15000 {'b'*64} 0 255"])
    raw.append("eof tick=0 ended=true")
    for name in TRANSFERS:
        lines.append(f"PASS {name} transitions=2 audio=true video=true injected={str(name in ('roundIncident','roundLate')).lower()}")
        for i,engine in enumerate(("ExoPlayer","Libmpv","ExoPlayer")):
            transfers.append(f"transfer {name} step={i} engine={engine} progress=60600")
    lines.extend([f"PASS caption paused={p} first=2000 position=5300 cleared=true audio=5300" for p in ("true","false")])
    data.update({"integrated-results.txt":lines, "transfer-samples.txt":transfers,
                 "recovery-samples.txt":raw, "display-samples.txt":displays})
    data["live-results.txt"] = [
        "::notice title=Live manifestBrief::PASS transient terminalCodes=[] attempts=1 errors=1 reloads=0 frames=1 audio=1 {'404': 1}",
        "::notice title=Live manifestDown::PASS bounded terminalCodes=[2004] attempts=2 errors=8 reloads=1 frames=1 audio=1 {'410': 8}",
        "::notice title=Live manifestTwice::PASS attempts=3 errors=8 reloads=2 frames=3 audio=3 {2=ms=60100 video=1100 audio=2400, 3=ms=60300 video=1440 audio=2400}",
        "::notice title=Live manifestDash::PASS attempts=2 errors=4 reloads=1 frames=2 audio=2 {2=ms=60209 video=1443 audio=2831}"]
    data["transport-results.txt"]=[f"::notice title={n}::PASS done" for n in ("Fixed engine UI","Manual engine UI","Native playback","RTSP playback")]
    return data

def evaluate(bundle):
    signed = tools["signed"]
    signed.__globals__["read"] = lambda key: "\n".join(bundle.get(key,[]))
    return signed(revision,"d"*64)

base = complete()
assert evaluate(base)==[], evaluate(base)
cases = [
    ("package-samples.txt",lambda rows:[x.replace("d"*64,"f"*64) for x in rows],"package-samples"),
    ("package-samples.txt",lambda rows:rows[::-1],"package-samples"),
    ("codec-reference-results.txt",lambda rows:[x.replace("4003","5001") for x in rows],"control beta.12"),
    ("recovery-samples.txt",lambda rows:[x.replace("H150","L150") for x in rows],"recovery-samples"),
    ("recovery-samples.txt",lambda rows:[x for x in rows if not x.startswith("linked tierSaved")],"recovery-samples"),
    ("codec-results.txt",lambda rows:[x.replace("end=307100","end=250000") for x in rows],"codec timing"),
    ("immediate-results.txt",lambda rows:rows[1:],"mpvNone1"),
    ("codec-results.txt",lambda rows:[],"file-main10"),
    ("startup.jsonl",lambda rows:rows[1:],"startup missing 35096ac6 cold 1"),
    ("live-results.txt",lambda rows:[x.partition("::PASS")[0]+"::PASS " for x in rows],"live evidence"),
    ("immediate-results.txt",lambda rows:[x.replace("first=2200 delta=20","first=-1 delta=-1") for x in rows],"SRT"),
    ("startup-samples.txt",lambda rows:[],"startup-samples"),
    ("startup.jsonl",lambda rows:[x.replace("firstFrame","x").replace("firstAudio","y") for x in rows],"firstFrame"),
    ("recovery-samples.txt",lambda rows:[],"recovery-samples"),
    ("display-samples.txt",lambda rows:[],"display-samples"),
    ("transfer-samples.txt",lambda rows:[],"transfer-samples"),
    ("display-samples.txt",lambda rows:[x.replace("b"*64,"a"*64) for x in rows],"display-samples"),
    ("subtitle-results.txt",lambda rows:["invisible"],"ASS visual"),
    ("startup.jsonl",lambda rows:rows+[rows[0]],"duplicate"),
    ("startup.jsonl",lambda rows:["{invalid"],"invalid startup"),
    ("startup.jsonl",lambda rows:[x.replace('"ms": 3500','"ms": null') for x in rows],"timeout"),
    ("recovery-samples.txt",lambda rows:[x.replace("audio=251000","audio=-1") for x in rows],"recovery-samples"),
    ("integrated-results.txt",lambda rows:[x.replace("PASS tierLocal","DIRECT tierLocal") for x in rows],"direct only"),
]
for key,mutate,label in cases:
    failures=evaluate(dict(base, **{key:mutate(base[key])}))
    assert any(label in name for name in failures), (label,failures[:4])
    if label=="firstFrame": assert any("firstAudio" in name for name in failures)
print(f"{len(cases)} isolated negative controls detected")

# The actual ARM64 job uses the published beta.32 as its independent control.
from startup_evidence import BETA15, BETA16, BETA17, BETA18, BETA19, BETA20, BETA21, BETA22, BETA23, BETA24, BETA25, BETA26, BETA27, BETA28, BETA29, BETA29R2, BETA30, BETA31, BETA32, TRIAL, pair_for_revision

def trial_bundle():
    result = complete()
    for key, lines in result.items():
        result[key] = [line.replace(CONTROL12, TRIAL.revision)
                       .replace(CONTROL_DIGEST, TRIAL.digest)
                       .replace("com.nuvio.plus.performance.beta12", TRIAL.package(True))
                       .replace("com.nuvio.plus.performance.beta13", TRIAL.package(False))
                       .replace("Original beta.12", f"Original beta.{TRIAL.control}") for line in lines]
    raw = result["recovery-samples.txt"]
    for name in tools["RECOVERY"]:
        tier = "L" if name.startswith("tier") else "H"
        raw.append(f"codec {name} profile=2 tier={tier} level=150 error=4003 support=3 action=EXHAUSTED")
    for name, direct in (("screenDirectLocal", True), ("tierForcedLocal", False)):
        engine = "ExoPlayer" if direct else "Libmpv"
        if direct:
            raw.append(f"codec {name} profile=1 tier=H level=150 error=null action=PLAYING")
        else:
            raw.extend([f"injected {name} unavailable-hevc", f"codec {name} profile=2 tier=L level=150 error=4001 support=3 action=EXHAUSTED",
                        f"origin {name} Media3 4001 L150",f"linked {name} t=1050"])
        kind = "DIRECT" if direct else "PASS"
        detail = "none errorMs=-1 switchMs=-1" if direct else "Media3 4001 errorMs=500 switchMs=990"
        line = (f"{kind} {name} engine={engine} linked={str(not direct).lower()} seek=247000 position=311000 "
                f"missing=0 stalls=0 crossed=false target=247000 reason={detail} avMs=6000 tookMs=66000")
        raw.extend(f"sample {name} t={n+2000} engine={engine} position={247000+n} audio={n+1} video={n+1}" for n in range(0,64001,4000))
        raw.append(line)
        result["integrated-results.txt"].append(line)
        result["display-samples.txt"].extend([f"{name} 12000 {'c'*64} 0 255",f"{name} 42000 {'e'*64} 0 255"])
    return result


def review_trial(bundle):
    signed = tools["signed"]
    signed.__globals__["read"] = lambda key: "\n".join(bundle.get(key, []))
    return signed(revision, "d"*64, TRIAL)


assert pair_for_revision(BETA16.revision) == BETA15
assert pair_for_revision(BETA17.revision) == BETA16
assert pair_for_revision(BETA18.revision) == BETA17
assert pair_for_revision(BETA19.revision) == BETA18
assert pair_for_revision(BETA20.revision) == BETA19
assert pair_for_revision(BETA21.revision) == BETA20
assert pair_for_revision(BETA22.revision) == BETA21
assert pair_for_revision(BETA23.revision) == BETA22
assert pair_for_revision(BETA24.revision) == BETA23
assert pair_for_revision(BETA25.revision) == BETA24
assert pair_for_revision(BETA26.revision) == BETA25
assert pair_for_revision(BETA27.revision) == BETA26
assert pair_for_revision(BETA28.revision) == BETA27
assert pair_for_revision(BETA29.revision) == BETA28
assert pair_for_revision(BETA29R2.revision) == BETA29
assert pair_for_revision(BETA30.revision) == BETA29R2
assert pair_for_revision(BETA31.revision) == BETA30
assert pair_for_revision(BETA32.revision) == BETA31
assert pair_for_revision(TRIAL.revision) == BETA32
assert pair_for_revision(revision) == TRIAL
assert (TRIAL.control, TRIAL.candidate) == (32, 33)
assert BETA29.package(True) == BETA28.package(False) == "com.nuvio.plus.performance.beta28r2"
assert BETA29R2.package(True) == BETA29.package(False) == "com.nuvio.plus.performance.beta29"
assert BETA30.package(True) == BETA29R2.package(False) == "com.nuvio.plus.performance.beta29r2"
assert BETA31.package(True) == BETA30.package(False) == "com.nuvio.plus.performance.beta30"
assert BETA32.package(True) == BETA31.package(False) == "com.nuvio.plus.performance.beta31"
assert TRIAL.package(True) == BETA32.package(False) == "com.nuvio.plus.performance.beta32"
assert TRIAL.package(False) == "com.nuvio.plus.performance.beta33"
assert pair_for_revision("e2554c6004be2c0d0bc54410a5874beb2d85b1e5").package(False) == "com.nuvio.plus.performance.beta28"
assert not review_trial(trial_bundle())
for name, replacement, reason in [
    ("injected tierForcedLocal", "", "injection tierForcedLocal"),
    ("codec tierForcedLocal", "", "codec count tierForcedLocal"),
    ("sample screenDirectLocal", "", "recovery-samples screenDirectLocal"),
    ("sample tierForcedLocal", "", "recovery-samples tierForcedLocal"),
    ("codec screenRemote", "codec screenRemote profile=2 level=150 tier=H support=3 action=STANDARD", "redundant fallback screenRemote"),
    ("linked tierForcedLocal", "", "recovery-samples tierForcedLocal"),
    ("sample screenDirectLocal t=6000 ", "sample screenDirectLocal t=6000 engine=ExoPlayer audio=1 video=1 position=251000", "recovery-samples screenDirectLocal"),
]:
    changed = trial_bundle()
    changed["recovery-samples.txt"] = [replacement if x.startswith(name) else x for x in changed["recovery-samples.txt"]]
    assert reason in review_trial(changed),reason
for key in ["screenDirectLocal","tierForcedLocal"]:
    changed = trial_bundle()
    changed["integrated-results.txt"] = [x for x in changed["integrated-results.txt"] if key not in x]
    assert key in review_trial(changed)
print("Separate direct playback and forced HEVC recovery verified")
for key, wrong, reason in [
    ("startup-samples.txt", TRIAL.package(False), "startup-samples"),
    ("package-samples.txt", TRIAL.package(False), "package-samples"),
    ("package-samples.txt", TRIAL.digest, "package-samples"),
    ("package-samples.txt", revision, "package-samples"),
    ("startup.jsonl", TRIAL.revision, "startup missing"),
]:
    example = trial_bundle()
    example[key] = [line.replace(wrong, "invalid") for line in example[key]]
    assert any(reason in failure for failure in review_trial(example))
assert review_trial(complete())
print("Current installation, control and 80 startup identities verified independently of archives")

# The two beta.15 symptoms must still be rejected, including when a summary says PASS.
for file, prefix, reason in [
    ("transfer-samples.txt", "transfer roundLive step=2", "transfer-samples roundLive"),
    ("recovery-samples.txt", "eof ", "recovery-samples tierLocal"),
]:
    example = trial_bundle()
    example[file] = [row for row in example[file] if not row.startswith(prefix)]
    assert reason in review_trial(example)
example = trial_bundle()
samples = example["recovery-samples.txt"]
index = max(i for i, line in enumerate(samples) if line.startswith("sample tierLocal "))
samples[index] = samples[index].split(" audio=")[0] + " audio=-1"
assert "recovery-samples tierLocal" in review_trial(example)
print("Missing live return, terminal audio and EOF rejected")

# Pair only complete stages from one observation, including old clock archives.
import contextlib
import io
import sys
import tempfile
with tempfile.TemporaryDirectory() as tmp:
    clock = Path(tmp) / "clock.txt"
    clock.write_text("1 none:true PASS\nstage=bound elapsed=50\nstage=load elapsed=110\n"
                     "stage=loaded elapsed=122\n2 none:true PASS\nstage=bound elapsed=70\n"
                     "3 none:false PASS\nstage=load elapsed=96\n4 off:false PASS\n"
                     "stage=request elapsed=35\nstage=bound elapsed=48\nstage=dispatch elapsed=50\n"
                     "stage=load elapsed=55\nstage=loaded elapsed=63\n")
    output = io.StringIO()
    saved = sys.argv
    try:
        sys.argv = ["summarize-mpv-clock.py", str(clock)]
        with contextlib.redirect_stdout(output):
            runpy.run_path(str(Path(__file__).with_name("summarize-mpv-clock.py")))
    finally:
        sys.argv = saved
    assert "bound-load=2/33.5/60" in output.getvalue()
    assert "load-loaded=2/10.0/12" in output.getvalue()
    assert "queue=1/2/2" in output.getvalue()
    assert "setup=1/5/5" in output.getvalue()
print("Per-trial MPV stages and archive coverage verified")

# Do not mix forced, failed, duplicate or direct controls into the natural recovery distribution.
phases = tools["hevc_recovery_phases"]
sample = ("PASS screenLocal engine=Libmpv linked=true seek=247022 position=549821 missing=0 stalls=0 "
          "crossed=false target=247000 reason=Media3 4003 errorMs=584 switchMs=1381 avMs=7838 tookMs=307223")
assert phases([sample, sample.replace("screenLocal", "tierForcedLocal")]) == (1, (584, 797, 6457, 7838))
assert phases([sample, sample]) == (0, ())
assert phases([sample.replace("584", "1500")]) == (0, ())
assert phases([sample.replace("PASS", "FAIL")]) == (0, ())

# Independent controls for the direct and redirected signed-APK transfers.
paired = [
    f"app={TRIAL.package(control)} transfer={load} media={'a' * 64} start=247000 reached=True completed={load}"
    for control, load in ((True, False), (False, False), (False, True))
] + ["offline state=Completed bytes=500"]
queue = [
    "queue end=missing state=Failed bytes=0", "queue end=upgrade state=Completed bytes=500", "PASS queue",
    f"saved bytes=500 sha={'b' * 64}", "PASS saved position=3100",
    f"expected bytes=500 sha={'b' * 64} GET direct/missing/upgrade/target/denied/compat/full=[1, 1, 1, 3, 2, 1, 3]",
    "queue end=denied state=Failed bytes=1200000",
    "queue end=compat state=Completed bytes=500", f"queue compat sha={'b' * 64}",
]
offline = tools["offline_valid"]
assert offline(TRIAL, paired, queue)
for index in range(len(paired)):
    assert not offline(TRIAL, paired[:index] + paired[index+1:], queue)
for index in range(len(queue)):
    assert not offline(TRIAL, paired, queue[:index] + queue[index+1:])
for index, old, new in ((3, "sha=b", "sha=f"), (4, "3100", "1"), (5, "[1,", "[2,"),
                        (5, "3, 2,", "2, 2,"), (5, "2, 1, 3]", "3, 1, 3]"), (6, "1200000", "0"),
                        (5, "1, 3]", "2, 3]"), (5, "1, 3]", "1, 4]"), (8, "sha=b", "sha=f")):
    changed = queue.copy()
    changed[index] = changed[index].replace(old, new)
    assert not offline(TRIAL, paired, changed)
print("Paired transfer, redirects, saved digest and local playback controls passed")
