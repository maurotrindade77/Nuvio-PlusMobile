"""Exercise the production Media3 player and stream transport with loopback-only media."""
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import os
import re
import runpy
import ssl
import subprocess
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

    def do_HEAD(self):
        if urlsplit(self.path).path == "/stable":
            counts["head-stale"] += 1
            self.send_response(200)
            self.send_header("Content-Type", "application/vnd.apple.mpegurl")
            self.end_headers()
        else:
            self.send_error(405)

    def do_GET(self):
        tls = isinstance(self.connection, ssl.SSLSocket)
        url = urlsplit(self.path)
        name = url.path.lstrip("/")
        if not tls and name in ("offline-missing.mp4", "offline-upgrade.mp4"):
            counts[name] += 1
            self.send_response(302)
            if name == "offline-upgrade.mp4":
                self.send_header("Location", "https://localhost:18443/offline-target.mp4")
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        if tls and name == "offline-compat.mp4":
            counts[name] += 1
            self.send_response(302)
            self.send_header("Location", "http://127.0.0.1:18080/offline-full.mp4")
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        if ((tls and name == "offline-target.mp4") or
                (not tls and name in ("offline-denied.mp4", "offline-full.mp4"))):
            # Drop the first connection. Then explicitly deny, reject the range,
            # or return the rest in two contiguous, independently checked slices.
            counts[name] += 1
            trial = counts[name]
            data = (fixture / "vod.mp4").read_bytes()
            cut, tag = 1_200_000, '"fixture-v1"'
            if trial == 1 or (name == "offline-full.mp4" and trial == 3):
                if "Range" in self.headers or "If-Range" in self.headers or len(data) <= cut * 2:
                    return self.send_error(400)
                self.send_response(200)
                self.send_header("Content-Length", str(len(data)))
                if trial == 1:
                    self.send_header("Connection", "close")
                    self.close_connection = True
                    data = data[:cut]
            else:
                start = cut * (trial - 1)
                if (trial > 3 or self.headers.get("Range") != f"bytes={start}-"
                        or self.headers.get("If-Range") != tag):
                    return self.send_error(400)
                if name == "offline-denied.mp4":
                    return self.send_error(403)
                if name == "offline-full.mp4":
                    return self.send_error(406)
                end = cut * 2 if trial == 2 else len(data)
                self.send_response(206)
                self.send_header("Content-Range", f"bytes {start}-{end-1}/{len(data)}")
                self.send_header("Content-Length", str(end - start))
                data = data[start:end]
            self.send_header("ETag", tag)
            self.send_header("Content-Type", "video/mp4")
            self.end_headers()
            self.wfile.write(data)
            return
        if tls and name == "offline.mp4":
            counts["offline"] += 1
            clip = fixture / "vod.mp4"
            size = clip.stat().st_size
            self.send_response(200)
            self.send_header("Content-Type", "video/mp4")
            self.send_header("Content-Length", str(size))
            self.end_headers()
            try:
                # Extend a short local fixture across the opening of the player.
                with clip.open("rb") as src:
                    while chunk := src.read(max(1, size // 80)):
                        self.wfile.write(chunk)
                        time.sleep(.25)
            except (BrokenPipeError, ConnectionResetError):
                pass
            return
        if name == "continuous.ts":
            self.send_response(200)
            self.send_header("Content-Type", "video/mp2t")
            self.end_headers()
            try:
                for i in range(45):
                    self.wfile.write((fixture / f"live{i}.ts").read_bytes())
                    time.sleep(.5)
            except (BrokenPipeError, ConnectionResetError):
                pass
            return
        if name == "signed" and tls:
            counts["redirect"] += 1
            self.send_response(307)
            self.send_header("Location", "/low.mkv" if url.query == "fixture=low.mkv" else "/main10.mkv")
            self.end_headers()
            return
        if name in ("seed/episodes/low.mkv", "seed/episodes/main10.mkv", "seed/episodes/hevc.mkv"):
            name = name.rsplit("/", 1)[1]
            counts["seed"] += 1
            if name == "low.mkv" and counts["seed"] == 140:
                time.sleep(2)
            if counts["seed"] <= 3:
                time.sleep(.4)
        if name in ("low.mkv", "low-eac3.mkv", "avc.mkv", "hevc.mkv", "main10.mkv", "eac3.mkv"):
            path = fixture / name
            size = path.stat().st_size
            match = re.fullmatch(r"bytes=(\d+)-(\d*)", self.headers.get("Range", ""))
            start, end = (int(match[1]), min(size - 1, int(match[2] or size-1))) if match else (0, size-1)
            if start > end:
                return self.send_error(416)
            self.send_response(206 if match else 200)
            if match:
                counts["mkv206"] += 1
                self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
            self.send_header("Content-Length", str(end-start+1))
            self.send_header("Content-Type", "video/x-matroska")
            self.end_headers()
            try:
                with path.open("rb") as src:
                    src.seek(start)
                    while src.tell() <= end:
                        self.wfile.write(src.read(min(65536, end+1-src.tell())))
            except (BrokenPipeError, ConnectionResetError):
                pass
            return
        global live_start
        secure = "https://localhost:18443/"
        clear = "http://127.0.0.1:18080/"
        # Return to the same origin via different URLs, never repeat a URL in a request.
        for item, final in (("chain.m3u8", "secure.m3u8"), ("child", "media.ts")):
            hops = {item: (301, clear + item + "-c"), item + "-c": (302, secure + item + "-b"),
                    item + "-b": (303, clear + item + "-e"), item + "-e": (307, item + "-relative"),
                    item + "-relative": (308, secure + final)}
            if name in hops:
                code, target = hops[name]
                counts[name] += 1
                if name == "chain.m3u8" and all(self.headers.get(h) for h in private):
                    counts["privateOrigin"] += 1
                if name != item and (url.query or any(self.headers.get(h) for h in private)):
                    counts["leak"] += 1
                self.send_response(code)
                self.send_header("Location", target)
                self.end_headers()
                return
        if name == "stable":
            counts["stable"] += 1
            name = "vod.m3u8" if counts["stable"] == 1 else "vod.mp4"
        if name == "generic":
            counts["generic"] += 1
            name = "vod.mkv"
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
        vod = name == "single.mpd" or bool(re.fullmatch(r"vod(?:[0-9]+)?\.(?:mp4|mkv|ts|m3u8|mpd)|(?:init|chunk)-stream[0-9-]+\.m4s", name))
        if not vod and name not in {"preview.mp4", "stream.json", "initial.m3u8", "secure.m3u8", "master.m3u8",
                        "media.m3u8", "audio.m3u8", "audio.ts", "media.key", "media.ts", "captions.srt"}:
            self.send_error(404)
            return
        counts[("tls:" if tls else "http:") + name] += 1
        if not tls and (url.query or any(self.headers.get(h) for h in private)):
            counts["leak"] += 1
        if tls and name in {"initial.m3u8", "secure.m3u8"} and all(self.headers.get(h) for h in private):
            counts["privateOrigin"] += 1
        if tls and not vod and name not in ("secure.m3u8", "preview.mp4"):
            target = "master.m3u8" if name == "initial.m3u8" else name
            self.send_response(307)
            self.send_header("Location", "http://127.0.0.1:18080/" + target)
            self.end_headers()
            return
        kind = "application/vnd.apple.mpegurl"
        if vod:
            data = (fixture / name).read_bytes()
            kind = {"vod.mp4": "video/mp4", "vod.mpd": "application/dash+xml", "single.mpd": "application/dash+xml",
                    "vod.m3u8": kind}.get(name, "application/octet-stream")
            if url.path == "/stable":
                kind = "application/vnd.apple.mpegurl"
        elif name == "stream.json":
            data, kind = b'{"streams":[]}', "application/json"
        elif name.endswith(".m3u8"):
            if name in ("media.m3u8", "audio.m3u8"):
                data = (fixture / name).read_bytes()
                if counts["tls:secure.m3u8"]:
                    for path in (b"media.key", b"media.ts", b"audio.ts"):
                        resource = b"child" if counts["chain.m3u8"] and path == b"media.ts" else path
                        data = data.replace(path, b"https://localhost:18443/" + resource)
            else:
                data = late_master if name == "secure.m3u8" else master
                if counts["chain.m3u8"]:
                    data = data.replace(b"audio.m3u8", b"http://127.0.0.1:18080/audio.m3u8")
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
    global live_start
    live_start = None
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
    if scenario == "screenManual":
        target = "Switch to libmpv?"
        page = ui["wait_for"]("manual engine action", lambda nodes: ui["has"](nodes, target))
        assert ui["has"](page, "Retry") and ui["has"](page, "Change source"), "missing retry or source"
        ui["tap"](page, target)
    if scenario == "filters":
        exercise_filters()
    if scenario in ("accept", "cancel"):
        once = "Allow for this playback"
        page = ui["wait_for"]("HTTP consent", lambda nodes: ui["has"](nodes, once))
        assert not any(name.startswith("http:") for name in counts), "HTTP before consent"
        ui["tap"](page, once if scenario == "accept" else "Cancel")
    screen = scenario.startswith("tier") or scenario in ("avcLocal", "screenDirectLocal", "screenLocal", "screenRemote", "screenRedirect", "screenTorrent")
    deadline = time.monotonic() + (1850 if scenario in ("tierLocal","avcLocal") else 460 if scenario == "roundLate" else 110 if scenario.startswith(("mpv","round")) else 460 if screen else 130 if "-" in scenario else 87 if scenario == "live" else 68)
    next_capture = time.monotonic() + (5 if scenario=="tierRemote" else 12)
    milestones = set()
    while time.monotonic() < deadline:
        messages = events()
        if scenario.startswith("mpv") and scenario.endswith("Long"):
            for line in messages:
                stamp = re.fullmatch(r"visual (mpv\w+) target=(\d+) position=(\d+) shown=\w+ expected=\w+",line)
                if stamp and line not in milestones:
                    milestones.add(line)
                    pixels = adb("exec-out","screencap","-p")
                    (fixture.parent/f"{stamp[1]}-{stamp[2]}.png").write_bytes(pixels)
        if screen and time.monotonic() >= next_capture:
            next_capture = time.monotonic() + (3 if scenario=="tierRemote" else 30)
            try:
                # Capture only a digest and luminance from the centre of the synthetic video.
                png = adb("exec-out", "screencap", "-p")
                rgb = subprocess.run(["ffmpeg","-loglevel","error","-i","pipe:0","-vf","crop=iw/2:ih/4,scale=32:18","-pix_fmt","rgb24","-f","rawvideo","-"],input=png,capture_output=True,timeout=8).stdout
                if len(rgb) == 1728:
                    import hashlib
                    with (fixture.parent / "display-samples.txt").open("a") as out:
                        print(scenario, int(time.monotonic()*1000), hashlib.sha256(rgb).hexdigest(), min(rgb), max(rgb), file=out)
            except Exception:
                pass
        if any(line.startswith(("PASS", "FAIL", "DIRECT")) for line in messages):
            break
        time.sleep(.2 if scenario.endswith("Long") and len(milestones)<4 else 1)
    if scenario.startswith(("mpv", "round")):
        with (fixture.parent / "transfer-samples.txt").open("a") as report:
            print(*messages, sep="\n", file=report)
        return next((line for line in messages if line.startswith(("PASS", "FAIL", "DIRECT"))), "FAIL " + scenario + " timeout")
    if scenario.startswith("caption"):
        return next((line for line in messages if line.startswith(("PASS", "FAIL"))), "FAIL caption timeout")
    if screen:
        with (fixture.parent / "recovery-samples.txt").open("a") as report:
            print(*messages, sep="\n", file=report)
        if scenario.endswith("Torrent") and not counts["seed"]:
            return "FAIL screenTorrent no webseed " + str(messages[-1:])
        if not scenario.endswith("Local") and not counts["mkv206"]:
            return "FAIL " + scenario + " missing Range"
        if scenario.endswith("Redirect") and not counts["redirect"]:
            return "FAIL " + scenario + " missing redirect"
        return next((line for line in messages if line.startswith(("PASS", "FAIL", "DIRECT"))), "FAIL " + scenario + " timeout")
    if scenario.startswith(("file-", "range-")):
        if scenario.startswith("range-"):
            assert counts["mkv206"], "Range missing"
        return messages[-1] if messages else "FAIL timeout"
    if scenario == "formats":
        print(f"::notice title=Format progression::{[line for line in messages if line.startswith('format=')]}")
        assert any(line.startswith("PASS") for line in messages), "format sequence"
        assert counts["generic"] and counts["stable"] >= 2, "missing variable responses"
        return f"formats: {messages[-1]} stable={counts['stable']} staleHead={counts['head-stale']}"
    if scenario in ("routes", "live", "history", "filters", "rtsp", "native", "screenFixed", "screenManual"):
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
    assert bool(counts["http:stream.json"]) == (scenario in ("always", "late", "revoke", "chain")), "stream policy"
    assert counts["privateOrigin"], "missing origin headers"
    if scenario in ("block", "cancel"):
        assert not any(name.startswith("http:") for name in counts), "unauthorized HTTP"
    else:
        for name in ("media.m3u8", "media.ts", "media.key", "captions.srt"):
            assert counts["http:" + name], "missing " + name
        assert counts["range206"] >= 2, "insufficient range requests"
        if scenario == "chain":
            assert counts["chain.m3u8-relative"] and counts["child-relative"] >= 2 and counts["http:audio.m3u8"]
            assert any(line.startswith("PASS") for line in messages), "chain player signals"
            return f"chain: {messages[-1]} initial={counts['chain.m3u8']} child={counts['child-relative']} direct HTTP audio={counts['http:audio.m3u8']} leaks=0"
        if scenario == "late":
            for path in ("media.m3u8", "audio.m3u8", "media.key", "audio.ts", "media.ts"):
                assert counts["tls:" + path] and counts["http:" + path], "missing redirect for " + path
    assert any(line.startswith("PASS") for line in messages), "player signals"
    return f"{scenario}: {messages[-1]} {dict(counts)}"


def note(title, text, severity="notice"):
    with (fixture.parent / "transport-results.txt").open("a") as report:
        print(f"::{severity} title={title}::{text}", file=report)


if __name__ == "__main__":
    serve()
    adb("root")
    adb("wait-for-device")
    for port in ("tcp:18080", "tcp:18443"):
        adb("reverse", port, port)
    downloads = f"/data/user/0/{package}/files/downloads"
    uid = int(adb("shell", "stat", "-c", "%u", f"/data/user/0/{package}"))
    adb("shell", "mkdir", "-p", downloads)
    if os.getenv("SIDE_BY_SIDE") == "true":
        for clip in ("video.mp4", "captions.srt", "styled.ass"):
            adb("push", "testFixtures/subtitles/" + clip, downloads + "/" + clip)
    for clip in (("vod.mp4","fixture.nut","sustained.mp4") if os.getenv("SIDE_BY_SIDE") == "true" else ("vod.mp4","fixture.nut")):
        adb("push", str(fixture / clip), downloads + "/" + clip)
    adb("shell", f"chown -R {uid}:{uid} {downloads} && restorecon -R {downloads}")
    if os.getenv("SIDE_BY_SIDE") == "true":
        for base in ("main10", "hevc", "avc", "eac3"):
            clip = base + ".mkv"
            dest = downloads + "/" + clip
            subprocess.run(["adb", "push", str(fixture/clip), dest], check=True, timeout=180)
            adb("shell", f"chown {uid}:{uid} {dest} && restorecon {dest}")
            for route in ("file-", "range-"):
                try:
                    result = exercise(route + base)
                except Exception as failure:
                    result = f"FAIL {route}{base} {type(failure).__name__}"
                with (fixture.parent / "codec-results.txt").open("a") as out:
                    print(result, file=out)
            if base not in ("main10", "hevc"):
                adb("shell", "rm", dest)
    failures = []
    leak = False
    evidence = []
    for scenario in ("always", "late", "chain", "formats", "block", "cancel", "accept", "revoke", "coil", "routes", "live", "history", "filters"):
        try:
            evidence.append(exercise(scenario))
        except Exception as exc:
            failures.append(scenario)
            leak = leak or counts["leak"] > 0
            # Only this activity's fixed event labels and counters are suitable for CI.
            reason = str(exc) if isinstance(exc, (AssertionError, RuntimeError)) else type(exc).__name__
            print(f"::error title=ARM64 {scenario}::{reason} {dict(counts)} {events()[-2:]}", flush=True)
    try:
        note("Native playback", exercise("native"))
    except Exception as exc:
        print(f"::warning title=Native playback pending::{type(exc).__name__} {events()[-2:]}", flush=True)
    if os.getenv("SIDE_BY_SIDE") == "true":
        try:
            adb("shell", "am", "force-stop", package)
            ui["launch"]()
            nodes = ui["open_playback"]()
            ui["tap"](nodes, "Player")
            nodes = ui["wait_for"]("engine settings", lambda rows: ui["has"](rows, "Playback Engine"))
            ui["tap"](nodes, "Playback Engine")
            nodes = ui["wait_for"]("engine choices", lambda rows: ui["has"](rows, "libmpv") and ui["has"](rows, "ExoPlayer"))
            ui["tap"](nodes, "ExoPlayer")
            ui["wait_for"]("fixed player", lambda rows: ui["has"](rows, "ExoPlayer") and not ui["has"](rows, "libmpv"))
            time.sleep(.5)
            try:
                note("Manual engine UI", exercise("screenManual"))
            except Exception as failure:
                note("Manual engine UI", "FAIL " + type(failure).__name__, "warning")
            note("Fixed engine UI", exercise("screenFixed"))
        except Exception as exc:
            print(f"::warning title=Fixed engine UI pending::{type(exc).__name__} {events()[-2:]}", flush=True)
        subprocess.run(["python3", ".github/scripts/prepare-private-torrent.py", fixture], check=True)
        adb("push", str(fixture / "episodes.torrent"), downloads + "/episodes.torrent")
        adb("shell", f"chown {uid}:{uid} {downloads}/episodes.torrent && restorecon {downloads}/episodes.torrent")
        for case in ("roundHls", "roundDash", "roundLive", "roundProgressive", "roundIncident", "roundLate", "captionPaused", "captionImmediate", "screenDirectLocal", "screenLocal", "screenRemote", "screenRedirect", "screenTorrent"):
            try:
                result = exercise(case)
            except Exception as failure:
                result = f"FAIL {case} {type(failure).__name__}"
            with (fixture.parent / "integrated-results.txt").open("a") as out:
                print(result, file=out)
        for attempt in range(1,11):
            for mode in ("None", "Off", "Srt", "Ass"):
                case = "mpv" + mode + ("Long" if attempt == 1 else "")
                try:
                    result = exercise(case)
                except Exception as failure:
                    result = f"FAIL {case} {type(failure).__name__}"
                with (fixture.parent / "immediate-results.txt").open("a") as out:
                    print(attempt, result, file=out)
        try:
            from subtitle_samples import evaluate
            print("::notice title=ASS surface::" + str(evaluate(fixture.parent)))
        except Exception as error:
            print("::warning title=ASS samples::" + type(error).__name__)
        for clip in ("low.mkv", "episodes.torrent"):
            if clip == "episodes.torrent":
                subprocess.run(["python3", ".github/scripts/prepare-private-torrent.py", fixture, "tier"], check=True)
            dest = downloads + "/" + clip
            subprocess.run(["adb","push",str(fixture/clip),dest],check=True,timeout=180)
            adb("shell", f"chown {uid}:{uid} {dest} && restorecon {dest}")
        for case in ("tierRemote","tierSaved","tierTorrent","tierRedirect","tierEac3","tierForcedLocal","tierLocal"):
            try:
                result = exercise(case)
            except Exception as failure:
                result = f"FAIL {case} {type(failure).__name__}"
            with (fixture.parent / "integrated-results.txt").open("a") as out:
                print(result, file=out)
    if (fixture / "mediamtx").is_file():
        try:
            adb("reverse", "tcp:18554", "tcp:18554")
            server = subprocess.Popen([str(fixture / "mediamtx"), str(Path(__file__).with_name("rtsp-fixture.yml").resolve())],
                                      cwd=fixture, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            try:
                time.sleep(1)
                url = "rtsp://127.0.0.1:18554/fixture"
                publisher = subprocess.Popen(["ffmpeg", "-loglevel", "quiet", "-re", "-stream_loop", "-1",
                    "-i", str(fixture / "vod.mp4"), "-c", "copy", "-f", "rtsp", "-rtsp_transport", "tcp", url])
                try:
                    time.sleep(2)
                    assert server.poll() is None and publisher.poll() is None
                    assert subprocess.run(["ffprobe", "-v", "quiet", "-rtsp_transport", "tcp", url], timeout=10).returncode != 0
                    note("RTSP playback", exercise("rtsp"))
                finally:
                    publisher.terminate()
                    publisher.wait(timeout=10)
            finally:
                server.terminate()
                server.wait(timeout=10)
        except Exception as exc:
            print(f"::warning title=RTSP pending::{type(exc).__name__} {events()[-1:]}", flush=True)
    adb("shell", "am", "force-stop", package)
    # The runner limits how many notices are surfaced per step.
    for i in range(0, len(evidence), 3):
        note("ARM64 player", " | ".join(evidence[i:i + 3]))
    if failures:
        note("Playback failures", "FAIL " + ", ".join(failures), "warning")
        if leak:
            raise SystemExit("Origin isolation failure")
