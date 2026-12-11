"""Exercise the production Media3 player and stream transport with loopback-only media."""
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import os
import re
import runpy
import ssl
import threading
import time
from urllib.parse import urlsplit

ui = runpy.run_path(str(Path(__file__).with_name("verify-playback-http-settings.py")))
adb, package = ui["adb"], ui["PACKAGE"]
fixture = Path(os.environ["RUNNER_TEMP"]) / "nuvio-hls"
counts = Counter()
live_start = None
master = b"#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1500000\nmedia.m3u8\n"
late_master = (
    b'#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",NAME="English",DEFAULT=YES,'
    b'AUTOSELECT=YES,LANGUAGE="en",URI="audio.m3u8"\n'
    b'#EXT-X-STREAM-INF:BANDWIDTH=1500000,CODECS="avc1.42c00d,mp4a.40.2",AUDIO="audio"\nmedia.m3u8\n'
)
private = ("Authorization", "Cookie", "Referer", "X-Provider")


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_GET(self):
        tls = isinstance(self.connection, ssl.SSLSocket)
        url = urlsplit(self.path)
        name = url.path.lstrip("/")
        global live_start
        if name in ("liveA.m3u8", "liveB.m3u8") or re.fullmatch(r"live[0-9]{1,2}\.ts", name):
            if live_start is None:
                live_start = time.monotonic()
            if name.endswith(".m3u8"):
                counts[name] += 1
                end = min(45, 7 + int((time.monotonic() - live_start) / 2))
                start = max(0, end - 10)
                data = (f"#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:{start}\n" +
                        "".join(f"#EXTINF:2.000,\nlive{n}.ts\n" for n in range(start, end))).encode()
                kind = "application/vnd.apple.mpegurl"
            else:
                counts["segments"] += 1
                if counts["segments"] == 4:
                    time.sleep(10)
                data = (fixture / name).read_bytes()
                kind = "video/mp2t"
            self.send_response(200)
            self.send_header("Content-Type", kind)
            self.send_header("Cache-Control", "no-store")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
            return
        if name in ("missing.png", "artwork.png"):
            counts[name] += 1
            if name == "missing.png":
                self.send_error(404)
                return
            data = (fixture / name).read_bytes()
            self.send_response(200)
            self.send_header("Content-Type", "image/png")
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(data)
            return
        if name.startswith("unselected-"):
            counts["unexpected-selection"] += 1
        if name not in {"preview.mp4", "stream.json", "initial.m3u8", "secure.m3u8", "master.m3u8",
                        "media.m3u8", "audio.m3u8", "audio.ts", "media.key", "media.ts", "captions.srt"}:
            self.send_error(404)
            return
        counts[("tls:" if tls else "http:") + name] += 1
        if not tls and (url.query or any(self.headers.get(h) for h in private)):
            counts["leak"] += 1
        if tls and name in {"initial.m3u8", "secure.m3u8"} and all(self.headers.get(h) for h in private):
            counts["privateOrigin"] += 1
        if tls and name not in ("secure.m3u8", "preview.mp4"):
            target = "master.m3u8" if name == "initial.m3u8" else name
            self.send_response(307)
            self.send_header("Location", "http://127.0.0.1:18080/" + target)
            self.end_headers()
            return
        kind = "application/vnd.apple.mpegurl"
        if name == "stream.json":
            data, kind = b'{"streams":[]}', "application/json"
        elif name.endswith(".m3u8"):
            if name in ("media.m3u8", "audio.m3u8"):
                data = (fixture / name).read_bytes()
                if counts["tls:secure.m3u8"]:
                    for path in (b"media.key", b"media.ts", b"audio.ts"):
                        data = data.replace(path, b"https://localhost:18443/" + path)
            else:
                data = late_master if name == "secure.m3u8" else master
        elif name == "captions.srt":
            data = b"1\n00:00:00,100 --> 00:00:20,000\nTest caption\n\n"
            kind = "application/x-subrip"
        else:
            data = (fixture / name).read_bytes()
            kind = {"media.ts": "video/mp2t", "audio.ts": "video/mp2t", "preview.mp4": "video/mp4"}.get(name, "application/octet-stream")
        byte_range = re.fullmatch(r"bytes=(\d+)-(\d*)", self.headers.get("Range", ""))
        if byte_range:
            start, end = byte_range.groups()
            last = min(int(end or len(data) - 1), len(data) - 1)
            self.send_response(206)
            self.send_header("Content-Range", f"bytes {start}-{last}/{len(data)}")
            data = data[int(start):last + 1]
            if name == "media.ts":
                counts["range206"] += 1
        else:
            self.send_response(200)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Content-Type", kind)
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        try:
            self.wfile.write(data)
        except (BrokenPipeError, ConnectionResetError):
            pass


def serve():
    for port in (18080, 18443):
        server = ThreadingHTTPServer(("127.0.0.1", port), Handler)
        if port == 18443:
            ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            ctx.load_cert_chain(fixture / "server.pem", fixture / "server.key")
            server.socket = ctx.wrap_socket(server.socket, server_side=True)
        threading.Thread(target=server.serve_forever, daemon=True).start()


def events():
    return adb("logcat", "-d", "-v", "raw", "-s", "NuvioFixture:W", "*:S").decode().splitlines()


def exercise_filters():
    def page(label):
        return ui["wait_for"](label, lambda nodes: ui["has"](nodes, label))

    def tap(label):
        ui["tap"](page(label), label)

    page("Append")
    initial = counts.copy()
    for index in range(3):
        if index:
            tap("Next panel")
        page("Unspecified")
        tap("Audio")
        tap("Dubbed (1)")
        tap("Append")
        page("Dubbed 720p")
        tap("Resolution")
        tap("1080p (1)")
        tap("Remove")
        page("No sources match these filters.")
        if index != 1:
            tap("Clear search")
            page("Unspecified")
    tap("Check media")
    assert counts == initial, "requests changed while filtering"


def exercise(scenario):
    adb("shell", "am", "force-stop", package)
    adb("logcat", "-c")
    counts.clear()
    if scenario == "filters":
        adb("shell", "wm", "size", "1440x1800")
        adb("shell", "wm", "density", "260")
    # MainActivity initializes Android storage and the guest profile, as on the device.
    ui["launch"]()
    time.sleep(2)
    result = adb("shell", "am", "start", "-W", "-n",
                 package + "/com.nuvio.app.features.player.PlaybackFixtureActivity",
                 "--es", "scenario", scenario)
    assert b"Status: ok" in result, "activity launch failed"
    if scenario == "filters":
        exercise_filters()
    if scenario in ("accept", "cancel"):
        once = "Allow for this playback"
        page = ui["wait_for"]("HTTP consent", lambda nodes: ui["has"](nodes, once))
        assert not any(name.startswith("http:") for name in counts), "HTTP before consent"
        ui["tap"](page, once if scenario == "accept" else "Cancel")
    deadline = time.monotonic() + (87 if scenario == "live" else 68)
    while time.monotonic() < deadline:
        messages = events()
        if any(line.startswith(("PASS", "FAIL")) for line in messages):
            break
        time.sleep(1)
    if scenario in ("routes", "live", "history", "filters"):
        if scenario == "live":
            assert counts["liveA.m3u8"] and counts["liveB.m3u8"], "both attempts required"
        assert any(line.startswith("PASS") for line in messages), "live diagnostics"
        return f"{scenario}: {messages[-1]} {dict(counts)}"
    if scenario == "coil":
        assert any(line.startswith("PASS") for line in messages), "Coil cache miss"
        assert counts == {"missing.png": 1, "artwork.png": 1}, "redundant Coil request"
        return f"Coil: {messages[-1]} {dict(counts)}"
    assert not counts["leak"], "origin isolation"
    assert counts["tls:stream.json"], "missing stream lookup"
    assert bool(counts["http:stream.json"]) == (scenario in ("always", "late", "revoke")), "stream policy"
    assert counts["privateOrigin"], "missing origin headers"
    if scenario in ("block", "cancel"):
        assert not any(name.startswith("http:") for name in counts), "unauthorized HTTP"
    else:
        for name in ("media.m3u8", "media.ts", "media.key", "captions.srt"):
            assert counts["http:" + name], "missing " + name
        assert counts["range206"] >= 2, "insufficient range requests"
        if scenario == "late":
            for path in ("media.m3u8", "audio.m3u8", "media.key", "audio.ts", "media.ts"):
                assert counts["tls:" + path] and counts["http:" + path], "missing redirect for " + path
    assert any(line.startswith("PASS") for line in messages), "player signals"
    return f"{scenario}: {messages[-1]} {dict(counts)}"


if __name__ == "__main__":
    serve()
    adb("root")
    adb("wait-for-device")
    for port in ("tcp:18080", "tcp:18443"):
        adb("reverse", port, port)
    failures = []
    evidence = []
    for scenario in ("always", "late", "block", "cancel", "accept", "revoke", "coil", "routes", "live", "history", "filters"):
        try:
            evidence.append(exercise(scenario))
        except Exception as exc:
            failures.append(scenario)
            # Only this activity's fixed event labels and counters are suitable for CI.
            reason = str(exc) if isinstance(exc, (AssertionError, RuntimeError)) else type(exc).__name__
            print(f"::error title=ARM64 {scenario}::{reason} {dict(counts)} {events()[-2:]}", flush=True)
    adb("shell", "am", "force-stop", package)
    # The runner limits how many notices are surfaced per step.
    for i in range(0, len(evidence), 2):
        print("::notice title=ARM64 player::" + " | ".join(evidence[i:i + 2]), flush=True)
    if failures:
        raise SystemExit("Playback checks failed: " + ", ".join(failures))
