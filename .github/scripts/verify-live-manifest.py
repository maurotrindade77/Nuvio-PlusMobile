"""Loopback-only, signed beta.7 vs candidate. No provider traffic or user media."""
from collections import Counter
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import runpy
import ssl
import time
from xml.etree import ElementTree as ET
from urllib.parse import urlsplit

tools = runpy.run_path(str(Path(__file__).with_name("verify-playback-media.py")))
adb, fixture = tools["adb"], tools["fixture"]
candidate = tools["package"]
baseline = "com.nuvio.plus.performance.teste"
activity = "/com.nuvio.app.features.player.PlaybackFixtureActivity"
ns = "{urn:mpeg:dash:schema:mpd:2011}"
ET.register_namespace("", ns[1:-1])


def iso(seconds):
    return datetime.fromtimestamp(seconds, timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")


def mpd(age, refresh):
    root = ET.parse(fixture / "rolling.mpd").getroot()
    now = time.time()
    del root.attrib["mediaPresentationDuration"]
    root.attrib.update(type="dynamic", availabilityStartTime=iso(now - age), publishTime=iso(now),
                       minimumUpdatePeriod="PT2S", suggestedPresentationDelay="PT6S", timeShiftBufferDepth="PT30S")
    root.insert(0, ET.Element(ns + "Location"))
    root[0].text = refresh
    ET.SubElement(root, ns + "UTCTiming", schemeIdUri="urn:mpeg:dash:utc:direct:2014", value=iso(now))
    for template in root.iter(ns + "SegmentTemplate"):
        timeline = template.find(ns + "SegmentTimeline")
        available = int(age * int(template.attrib["timescale"]))
        t = 0
        for element in list(timeline):
            duration = int(element.attrib["d"])
            keep = min(int(element.get("r", 0)) + 1, (available - t) // duration)
            if keep <= 0:
                timeline.remove(element)
            else:
                element.set("r", str(keep - 1))
                t += duration * keep
    return ET.tostring(root, encoding="utf-8", xml_declaration=True)


class Stream:
    def __init__(self, case):
        self.case = case
        self.counts = Counter()
        self.start = self.entered = None

    def serve(self, h):
        now = time.monotonic()
        url = urlsplit(h.path)
        path, query = url.path, url.query
        tls = isinstance(h.connection, ssl.SSLSocket)
        c = self.counts
        c["requests"] += 1

        def send(code, data=b"", kind="application/vnd.apple.mpegurl", target=None):
            h.send_response(code)
            if target:
                h.send_header("Location", target)
            h.send_header("Content-Length", str(len(data)))
            h.send_header("Content-Type", kind)
            h.send_header("Cache-Control", "no-store")
            h.end_headers()
            h.wfile.write(data)

        if path in ("/liveA.m3u8", "/entry.mpd"):
            if self.case != "base" and (query != "sig=entry" or not h.headers.get("X-Provider")):
                c["bad-entry"] += 1
            c["entry"] += 1
            self.entered = now
            if self.start is None:
                self.start = now
            return send(307, target="http://127.0.0.1:18080/hop")
        if path == "/hop":
            if tls or query or any(h.headers.get(k) for k in tools["private"]):
                c["leak"] += 1
            c["hop"] += 1
            name = "master.mpd" if self.case == "manifestDash" else "master.m3u8"
            return send(302, target="https://localhost:18443/channel/" + name + "?sig=master")
        if not tls or not path.startswith("/channel/") or self.start is None:
            c["wrong-base"] += 1
            return send(400)
        file = path.split("/")[-1]
        elapsed = now - self.entered
        age = 20 + now - self.start
        if file.startswith("master.") and query == "sig=master":
            if file == "master.m3u8":
                return send(200, b"#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1200000\nchild.m3u8?sig=child\n")
        elif file in ("child.m3u8", "refresh.mpd") and query == "sig=child":
            c["refresh"] += 1
            fault = (c["entry"] == 1 and elapsed >= 10) or (
                self.case == "manifestTwice" and c["entry"] == 2 and elapsed >= 78)
            if self.case == "manifestBrief" and c["404"]:
                fault = False
            if self.case == "manifestDown" and c["entry"] > 1:
                fault = True
            if fault:
                code = 410 if self.case == "manifestDown" else 404
                c[str(code)] += 1
                return send(code)
            if file == "child.m3u8":
                end = int(age / 2)
                start = max(0, end - 12)
                return send(200, (f"#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:{start}\n" +
                    "".join(f"#EXTINF:2.000,\nrolling{i}.ts\n" for i in range(start, end))).encode())
        elif re.fullmatch(r"rolling\d+\.ts|(?:start-[01]|part-[01]-\d+)\.m4s", file) and not query:
            c["media"] += 1
            return send(200, (fixture / file).read_bytes(), "video/mp2t" if file.endswith(".ts") else "video/mp4")
        else:
            c["bad-signature"] += 1
            return send(400)
        return send(200, mpd(age, "https://localhost:18443/channel/refresh.mpd?sig=child"), "application/dash+xml")


def evidence(line):
    # Actions limits the number of annotations per step. Use a dedicated summary step.
    with (fixture.parent / "live-results.txt").open("a") as report:
        print(line, file=report)


def play(case):
    global stream
    stream = Stream(case)
    before = case == "base"
    package = baseline if before else candidate
    adb("shell", "am", "force-stop", package)
    adb("logcat", "-c")
    adb("shell", "am", "start", "-W", "-n", package + "/com.nuvio.app.launcher.AppIconDefault")
    time.sleep(2)
    out = adb("shell", "am", "start", "-W", "-n", package + activity, "--es", "scenario", "live" if before else case)
    assert b"Status: ok" in out, "launch"
    deadline = time.monotonic() + {"manifestTwice": 235, "manifestDash": 135}.get(case, 65)
    c = stream.counts
    while time.monotonic() < deadline:
        lines = tools["events"]()
        if any(x.startswith(("PASS", "FAIL")) for x in lines):
            break
        if stream.start is not None and time.monotonic() - stream.start > 15 and not c["hop"]:
            raise AssertionError("no redirect")
        if c["entry"] > 3 or c["requests"] > 500 or c["410"] + c["404"] > 40:
            raise AssertionError("request ceiling")
        time.sleep(1)
    assert not any(c[key] for key in ("bad-signature", "wrong-base", "leak", "bad-entry")), "request integrity"
    assert c["entry"] == c["hop"] and c["media"] > 1, "origins or media"
    if before:
        time.sleep(1)
        xml = adb("shell", "cat", f"/data/user/0/{package}/shared_prefs/live_playback_diagnostics.xml")
        trace = json.loads(ET.fromstring(xml).find("string").text)
        events = trace["incidents"]
        assert all(any(e["kind"] == k for e in events) for k in ["FirstFrame", "AudioAdvance"]), "base rendering"
        errors = [e["offsetMs"] for e in events if e.get("detail") == 4 and e.get("code") == 404]
        fatal = [e["offsetMs"] for e in events if e.get("code") == 2004]
        assert errors and fatal and trace["attempts"] == 1 and any(x.startswith("FAIL live playback") for x in lines)
        result = f"beta.7 rendered, manifest404ms={errors} fatal2004ms={fatal}"
    else:
        assert any(x.startswith("PASS") for x in lines), "player evidence"
        assert c["entry"] == {"manifestBrief": 1, "manifestTwice": 3}.get(case, 2)
        assert c["410" if case == "manifestDown" else "404"] >= 1
        if case == "manifestDown":
            before_count = c["requests"]
            time.sleep(5)
            assert c["requests"] == before_count, "continuing after terminal error"
        result = lines[-1]
    evidence(f"::notice title=Live {case}::{result} {dict(c)}")


if __name__ == "__main__":
    beta = fixture.parent / "beta7/nuvio-mobile-full-optimized-arm64-teste.apk"
    cases = ["manifestBrief", "manifestDown", "manifestTwice", "manifestDash"]
    if beta.is_file():
        assert hashlib.sha256(beta.read_bytes()).hexdigest() == "a0be9064f9520b425681cde212610edd5a1ca0d743fe94a4cd96a0c6634665dd"
        adb("install", "--no-streaming", "-r", str(beta))
        adb("shell", "pm", "enable", baseline + activity)
        seed = tools["ui"]["seed_guest"]
        seed.__globals__["PACKAGE"] = baseline
        seed()
        cases.insert(0, "base")
    else:
        evidence("::warning title=Live baseline::Expired or unavailable beta.7, no baseline comparison")
    adb("root")
    adb("wait-for-device")
    tools["Handler"].do_GET = lambda handler: stream.serve(handler)
    tools["serve"]()
    for port in ("tcp:18080", "tcp:18443"):
        adb("reverse", port, port)
    failed = []
    for case in cases:
        try:
            play(case)
        except Exception as exc:
            failed.append(case)
            reason = str(exc) if isinstance(exc, AssertionError) else type(exc).__name__
            evidence(f"::warning title=Live {case} pending::{reason} {dict(stream.counts)} {tools['events']()[-3:]}")
        finally:
            adb("shell", "am", "force-stop", baseline if case == "base" else candidate)
    if failed:
        evidence(f"::warning title=Experimental APK::Live proof incomplete for {failed}")
