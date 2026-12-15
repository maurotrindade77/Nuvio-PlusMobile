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
