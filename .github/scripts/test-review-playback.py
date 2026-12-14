"""Standalone CI regression checks. Historical codecs are a different metric."""
import runpy
from pathlib import Path

tools = runpy.run_path(str(Path(__file__).with_name("review-playback.py")))
revision = "c"*40
records = [dict(revision=sha, scenario="hls", metric="checkpoint2600", mode=mode, attempt=n,
                ms=3500,environment="arm64-translated-api36")
           for sha in (tools["BASE"],revision) for mode in ("cold","warm") for n in range(1,21)]
controls = ["Original beta.9 file-main10::FAIL","Original beta.9 range-main10::FAIL"]
assert all("FAIL" in line for line in controls)
check = tools["startup"]
assert not check(records,revision)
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
