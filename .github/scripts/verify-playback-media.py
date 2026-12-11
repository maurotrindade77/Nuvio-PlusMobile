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
master = b"#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1500000\nmedia.m3u8\n"
private = ("Authorization", "Cookie", "Referer", "X-Provider")


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_GET(self):
        tls = isinstance(self.connection, ssl.SSLSocket)
        url = urlsplit(self.path)
        name = url.path.lstrip("/")
        if name not in {"stream.json", "initial.m3u8", "secure.m3u8", "master.m3u8",
                        "media.m3u8", "media.key", "media.ts", "captions.srt"}:
            self.send_error(404)
            return
        counts[("tls:" if tls else "http:") + name] += 1
        if not tls and (url.query or any(self.headers.get(h) for h in private)):
            counts["leak"] += 1
        if tls and name in {"initial.m3u8", "secure.m3u8"} and all(self.headers.get(h) for h in private):
            counts["privateOrigin"] += 1
        if tls and name != "secure.m3u8":
            target = "master.m3u8" if name == "initial.m3u8" else name
            self.send_response(307)
            self.send_header("Location", "http://127.0.0.1:18080/" + target)
            self.end_headers()
            return
        kind = "application/vnd.apple.mpegurl"
        if name == "stream.json":
            data, kind = b'{"streams":[]}', "application/json"
        elif name.endswith(".m3u8"):
            data = (fixture / name).read_bytes() if name == "media.m3u8" else master
        elif name == "captions.srt":
            data = b"1\n00:00:00,100 --> 00:00:20,000\nTest caption\n\n"
            kind = "application/x-subrip"
        else:
            data = (fixture / name).read_bytes()
            kind = "video/mp2t" if name.endswith(".ts") else "application/octet-stream"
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


def exercise(scenario):
    adb("shell", "am", "force-stop", package)
    adb("logcat", "-c")
    counts.clear()
    result = adb("shell", "am", "start", "-W", "-n",
                 package + "/com.nuvio.app.features.player.PlaybackFixtureActivity",
                 "--es", "scenario", scenario)
    assert b"Status: ok" in result, "activity launch failed"
    if scenario in ("accept", "cancel"):
        once = "Allow for this playback"
        page = ui["wait_for"]("HTTP consent", lambda nodes: ui["has"](nodes, once))
        assert not any(name.startswith("http:") for name in counts), "HTTP before consent"
        ui["tap"](page, once if scenario == "accept" else "Cancel")
    deadline = time.monotonic() + 68
    while time.monotonic() < deadline:
        messages = events()
        if any(line.startswith(("PASS", "FAIL")) for line in messages):
            break
        time.sleep(1)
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
            assert counts["tls:media.m3u8"], "missing child redirect"
    assert any(line.startswith("PASS") for line in messages), "player signals"
    print(f"::notice title=ARM64 {scenario}::{messages[-1]} {dict(counts)}", flush=True)


if __name__ == "__main__":
    serve()
    adb("root")
    adb("wait-for-device")
    for port in ("tcp:18080", "tcp:18443"):
        adb("reverse", port, port)
    failures = []
    for scenario in ("always", "late", "block", "cancel", "accept", "revoke"):
        try:
            exercise(scenario)
        except Exception as exc:
            failures.append(scenario)
            # Only this activity's fixed event labels and counters are suitable for CI.
            reason = str(exc) if isinstance(exc, (AssertionError, RuntimeError)) else type(exc).__name__
            print(f"::error title=ARM64 {scenario}::{reason} {dict(counts)} {events()[-2:]}", flush=True)
    adb("shell", "am", "force-stop", package)
    if failures:
        raise SystemExit("Playback checks failed: " + ", ".join(failures))
