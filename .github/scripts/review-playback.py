"""Keep functional failures separate from the integrity gate for experimental builds."""
import os
import re
import sys
from pathlib import Path


def read(name):
    file = Path(name)
    return file.read_text() if file.is_file() else ""


def missing(text, labels):
    return [label for label in labels if not re.search(r"^PASS " + re.escape(label) + r"\b", text, re.M)]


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
    failures = []
    if mode == "mpv":
        lines = read("matrix-results").splitlines()
        for i in range(1, 4):
            cells = [line for line in lines if line.startswith(str(i) + " ")]
            failed = [c.split()[1] for c in cells if " PASS" not in c]
            if len(cells) != 11 or failed:
                failures.append(str(i))
            print(f"::notice title=MPV round {i}::including original, passed {len(cells)-len(failed)}/11, failed {failed}")
    else:
        results = read("codec-results.txt")
        isolated = missing(results, [route + clip for route in ("file-", "range-")
                                     for clip in ("avc", "hevc", "main10", "eac3")])
        print(f"::notice title=Isolated missing or failed::{isolated}")
        failures.extend(isolated)
        integrated = read("integrated-results.txt")
        if integrated.count("PASS caption ") != 2:
            failures.append("caption")
        failures.extend(missing(integrated, ["screenLocal", "screenRemote", "screenRedirect", "screenTorrent"]))
        for key in ("live", "transport", "startup"):
            text = read(key + "-results.txt")
            if not text or "FAIL" in text or "pending" in text or "incomplete" in text:
                failures.append(key)
        for label in ("Fixed engine UI", "Manual engine UI", "Native playback", "RTSP playback"):
            if label not in read("transport-results.txt"):
                failures.append(label)
    result = "INCOMPLETE / FAILED " + str(failures) if failures else "PASS measured cases only"
    print(f"::{'warning' if failures else 'notice'} title=Technical acceptance {mode}::{result}")
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
        print(f"**{mode}** {result}. Experimental build. Physical validation outstanding.", file=summary)


if __name__ == "__main__":
    review()
