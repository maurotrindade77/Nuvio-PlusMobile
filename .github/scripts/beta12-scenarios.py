"""Exercise the signed APK with an ephemeral guest and a controlled add-on on the runner."""
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import re
import runpy
import threading
import time
from urllib.request import urlopen
from urllib.parse import unquote, urlsplit

ui = runpy.run_path(str(Path(__file__).with_name("verify-playback-http-settings.py")))
adb, screen, has, tap = (ui[k] for k in ("adb", "screen", "has", "tap"))
package = ui["PACKAGE"]
output = Path(os.environ["RUNNER_TEMP"]) / "arm64-http-settings"
fixtures = output.parent / "nuvio-hls"
counts = Counter()
shows = {52814: ("Halo", "tt2934286"), 84773: ("The Rings of Power", "tt7631058")}
samples = {}


class Addon(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_GET(self):
        path = unquote(urlsplit(self.path).path)
        name = "Studio A" if path.startswith("/a/") else "Studio B"
        if path.endswith("manifest.json"):
            result = dict(id="ci.tv", name=name, version="1.0.0", types=["tv", "series"],
                          resources=["catalog", "meta", "stream"],
                          catalogs=[dict(id="tv", name="TV", type="tv",
                                         extra=[dict(name="genre", options=["Esportes", "Cinema"]), dict(name="skip")])])
        elif "/catalog/tv/" in path:
            counts["catalog"] += 1
            items = [] if "skip=0" not in path and "skip=" in path else [
                dict(id="fixture" + x, name="Channel " + x, type="tv") for x in "ABCDEF"]
            result = dict(metas=items)
        elif "/stream/tv/" in path:
            counts["stream"] += 1
            result = dict(streams=[dict(name="Watch live", title="Local TV", url="http://127.0.0.1:18192/vod.m3u8")])
        elif "/meta/series/" in path:
            show = next((key for key, (_, imdb) in shows.items() if str(key) in path or imdb in path), None)
            if show not in samples:
                return self.send_error(404)
            title, imdb = shows[show]
            result = dict(meta=dict(type="series", id="tmdb:" + str(show), name=title, imdb_id=imdb,
                                    videos=[dict(id=row["tconst"], imdb_id=row["tconst"], title=row["name"],
                                                 season=1, episode=row["episode_number"], runtime=row["runtime"],
                                                 released=row["air_date"] + "T00:00:00.000Z")
                                            for row in samples[show]]))
        elif re.fullmatch(r"/vod[0-9]*\.(ts|m3u8)", path):
            target = fixtures / path[1:]
            if not target.is_file():
                return self.send_error(404)
            data = target.read_bytes()
            counts["body"] += len(data)
            return self.send(data, "video/mp2t" if path.endswith(".ts") else "application/vnd.apple.mpegurl")
        else:
            return self.send_error(404)
        self.send(json.dumps(result).encode(), "application/json")

    def send(self, data, mime):
        self.send_response(200)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


def shot(name):
    time.sleep(1)
    ui["capture"](output, name + ".png")


def click(label, scroll=False):
    for _ in range(6):
        nodes = screen()
        if has(nodes, label):
            tap(nodes, label)
            return
        if scroll:
            adb("shell", "input", "swipe", "350", "1070", "350", "600", "400")
        time.sleep(.6)
    raise ValueError("missing " + label)


def restart():
    adb("shell", "am", "force-stop", package)
    ui["launch"]()
    time.sleep(4)


def configure(enabled):
    adb("shell", "am", "force-stop", package)
    adb("root")
    adb("wait-for-device")
    directory = "/data/user/0/" + package
    uid = int(adb("shell", "stat", "-c", "%u", directory))
    assert uid >= 10000
    pref = directory + "/shared_prefs/nuvio_addons.xml"
    urls = "\n".join("http://127.0.0.1:18192/" + source + "/manifest.json" for source in "ab") if enabled else ""
    xml = '<map><string name="installed_manifest_urls_1">' + urls + '</string></map>'
    adb("shell", "-T", f"cat > {pref} && chown {uid}:{uid} {pref} && chmod 600 {pref} && restorecon {pref}", data=xml.encode())
    adb("unroot")
    adb("wait-for-device")
    adb("reverse", "tcp:18192", "tcp:18192")


def tv():
    restart()
    start = time.monotonic()
    click("Live TV")
    page = ui["wait_for"]("controlled list", lambda nodes: has(nodes, "Channel A"))
    print(f"::notice title=TV list::UIAutomator elapsed={time.monotonic()-start:.2f}s counts={dict(counts)}")
    shot("tv-joined")
    click("Favorite · Channel A")
    click("Favorites")
    shot("tv-starred")
    assert counts["stream"] == 0
    click("Channel A")
    time.sleep(5)
    shot("tv-selection")
    page = screen()
    if has(page, "Watch live"):
        tap(page, "Watch live")
    elif has(page, "Local TV"):
        tap(page, "Local TV")
    time.sleep(12)
    shot("tv-playing")
    restart()
    click("Live TV")
    click("Recent")
    shot("tv-confirmed")
    print("::notice title=TV guest::Recent=" + str(has(screen(), "Channel A")) + " counts=" + str(dict(counts)))


def history():
    restart()
    click("Profile")
    click("Network", True)
    click("Consumo de internet")
    click("Reproduções deste perfil")
    click("Channel A", True)
    adb("shell", "input", "swipe", "350", "1100", "350", "670", "350")
    shot("expanded")


def series(show):
    with urlopen(f"https://seriesgraph.com/api/shows/{show}/season-ratings", timeout=15) as response:
        seasons = json.load(response)
    rows = next(s for s in seasons if s["season_number"] == 1)["episodes"]
    samples[show] = [next(row for row in rows if row["episode_number"] == n) for n in (1, 2)]
    ratings = [row["imdb_rating"] for row in samples[show]]
    restart()
    adb("shell", "am", "start", "-W", "-a", "android.intent.action.VIEW", "-d", f"nuvio://series/tmdb:{show}", package)
    time.sleep(10)
    for i in range(4):
        nodes = screen()
        found = [rating for rating in ratings if has(nodes, str(rating))]
        print(f"::notice title=SeriesGraph::{show} expected={ratings} visible values={found}")
        shot(f"series-{show}-{i}")
        if found:
            adb("shell", "input", "swipe", "620", "950", "80", "950", "500")
            shot(f"series-{show}-next")
        adb("shell", "input", "swipe", "360", "1050", "360", "620", "500")


if __name__ == "__main__":
    service = ThreadingHTTPServer(("127.0.0.1", 18192), Addon)
    threading.Thread(target=service.serve_forever, daemon=True).start()
    try:
        configure(True)
        for label, check in [("tv", tv), ("history", history), ("halo", lambda: series(52814)), ("rings", lambda: series(84773))]:
            try:
                check()
            except Exception as error:
                print(f"::warning title=Guest {label}::{type(error).__name__}")
                shot(label + "-incomplete")
    finally:
        configure(False)
        service.shutdown()
