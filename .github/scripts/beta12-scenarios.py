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
            if getattr(self.server, "fail_b", False) and name == "Studio B":
                counts["failed_b"] += 1
                return self.send_error(503)
            if "genre=Esportes" in path:
                counts["sports_" + name[-1]] += 1
            if "skip=" in path and "skip=0" not in path:
                counts["pagination"] += 1
            items = [] if "skip=0" not in path and "skip=" in path else [
                dict(id="fixture" + x, name="Channel " + x, type="tv") for x in "ABCDEF"]
            if getattr(self.server, "history_check", False):
                # Keep equal IDs between origins, with distinct visible names for the UI test.
                for item, letter in zip(items, "ACEGIK" if name == "Studio A" else "BDFHJL"):
                    item["name"] = "Channel " + letter
            result = dict(metas=items)
        elif "/stream/tv/" in path:
            counts["stream"] += 1
            result = dict(streams=[dict(name="Watch live", title="Local TV", url="http://10.0.2.2:18192/vod.m3u8")])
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


def tv(graceful=False):
    restart()
    start = time.monotonic()
    click("Live TV")
    page = ui["wait_for"]("controlled list", lambda nodes: has(nodes, "Channel A"))
    print(f"::notice title=TV list::UIAutomator elapsed={time.monotonic()-start:.2f}s counts={dict(counts)}")
    shot("tv-joined")
    adb("shell", "input", "swipe", "390", "1160", "390", "570", "550")
    shot("tv-origins")
    adb("shell", "input", "swipe", "390", "440", "390", "1300", "450")
    time.sleep(1)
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
    if graceful:
        adb("shell", "input", "keyevent", "BACK")
        time.sleep(2)
        adb("shell", "input", "keyevent", "HOME")
        time.sleep(7)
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
    shot("profile-active")
    for period, tag in [("12 meses", "rolling"), ("Este ano", "year"), ("Semana", "week")]:
        click(period)
        shot("active-" + tag)
    click("Channel A", True)
    adb("shell", "input", "swipe", "350", "1100", "350", "670", "350")
    shot("expanded")
    adb("shell", "am", "force-stop", package)
    adb("root")
    adb("wait-for-device")
    try:
        ledger = json.loads(adb("shell", "cat", f"/data/user/0/{package}/no_backup/mobile-usage.json"))
        profiles = [v for v in ledger["profiles"].values() if v.get("history")]
        assert len(profiles) == 1
        profile = profiles[0]
        assert len(profile["stars"]) == len(profile["recent"]) == len(profile["history"]) == 1
        item = profile["history"][0]
        assert item["kind"] == "Canais"
        rx = item.get("volume", {}).get("rx")
        print(f"::notice title=Channel usage::received={rx} served={counts['body']} watchedMs={item.get('watched')}")
        assert rx == counts["body"] and rx > 0, "Media count mismatch"
    finally:
        adb("unroot")
        adb("wait-for-device")
        adb("reverse", "tcp:18192", "tcp:18192")


def isolation():
    def profile(index):
        adb("shell", "am", "force-stop", package)
        adb("root")
        adb("wait-for-device")
        try:
            pref = f"/data/user/0/{package}/shared_prefs/nuvio_profile_cache.xml"
            guest = ui["GUEST_ID"]
            payload = dict(userId=guest, profiles=[dict(user_id=guest, profile_index=index, name="CI Guest")])
            data = '<map><string name="profile_payload">' + json.dumps(payload) + '</string></map>'
            adb("shell", "-T", f"cat > {pref}", data=data.encode())
        finally:
            adb("unroot")
            adb("wait-for-device")
            adb("reverse", "tcp:18192", "tcp:18192")
        restart()

    try:
        profile(2)
        click("Live TV")
        for tab in ["Favorites", "Recent"]:
            click(tab)
            shot("second-" + tab)
            assert not has(screen(), "Channel A")
        restart()
        click("Profile")
        click("Network", True)
        click("Consumo de internet")
        click("Reproduções deste perfil")
        adb("shell", "input", "swipe", "350", "1170", "350", "300", "400")
        shot("second-history")
        assert has(screen(), "Nenhuma reprodução confirmada")
    finally:
        profile(1)
    click("Live TV")
    click("Recent")
    assert has(screen(), "Channel A")
    click("Clear")
    modal = ui["wait_for"]("clear recent", lambda nodes: has(nodes, "Clear recent channels?"))
    tap(modal, "Clear", last=True)
    time.sleep(1)
    assert not has(screen(), "Channel A")
    shot("tv-cleared")
    click("Favorites")
    assert has(screen(), "Channel A")
    shot("tv-preserved")
    restart()
    click("Profile")
    click("Network", True)
    click("Consumo de internet")
    click("Channel A", True)
    shot("preserved-history")
    print("::notice title=Scope::Second guest profile empty. First profile restored. Clearing recent kept favorite and usage.")


def two_histories():
    """Run real player selections, then audit sanitized numbers from the emulator's guest."""
    assert os.getenv("GITHUB_ACTIONS") == "true" and adb("get-serialno").startswith(b"emulator-")
    adb("root")
    adb("reverse", "tcp:18192", "tcp:18192")
    adb("shell", "wm", "size", "720x2520")
    expected = ""
    previous = 0
    path = f"/data/user/0/{package}/no_backup/mobile-usage.json"
    for index, letter in enumerate("ABCDEFGHIJKBABCDEFGHIJKLE", 1):
        adb("shell", "am", "force-stop", package)
        ui["launch"]()
        click("Live TV")
        click("Channel " + letter, True)
        click("Watch live")
        expected = (letter + expected.replace(letter, ""))[:10]
        time.sleep(7)
        adb("shell", "input", "keyevent", "HOME")
        time.sleep(6)
        ledger = json.loads(adb("shell", "cat", path))
        profiles = [v for v in ledger["profiles"].values() if v.get("history")]
        assert len(profiles) == 1
        profile = profiles[0]
        recent = "".join(item["title"][-1] for item in profile["recent"])
        history = "".join(item["title"][-1] for item in profile["history"])
        item = profile["history"][0]
        received = item.get("volume", {}).get("rx", 0)
        total = sum(day.get("Canais", {}).get("rx", 0) for day in profile["days"].values())
        record = (f"{index} {letter} recent={recent} history={history} received={received} "
                  f"total={total} served={counts['body']} watched={item.get('watched', 0)}")
        print("::notice title=History::" + record, flush=True)
        with (output / "history-check.txt").open("a") as report:
            print(record, file=report)
        assert expected == recent == history
        assert item["source"] == ("Studio A" if letter in "ACEGIK" else "Studio B")
        assert received > 0 and total == previous + received
        previous = total
    assert expected == "ELKJIHGFDC"
    restart()
    click("Live TV")
    click("Recent")
    shot("tv-ten")
    assert counts["body"] == previous


def localized_tv(service):
    # Only the synthetic test guest of recheck-beta12.py, after the ratings checks.
    assert os.getenv("GITHUB_ACTIONS") == "true" and adb("get-serialno").startswith(b"emulator-")
    adb("shell", "am", "force-stop", package)
    adb("root")
    try:
        folder = f"/data/user/0/{package}"
        uid = int(adb("shell", "stat", "-c", "%u", folder))
        assert uid >= 10000
        pref = folder + "/shared_prefs/nuvio_theme_settings.xml"
        data = b'<map><string name="selected_app_language">pt-BR</string></map>'
        adb("shell", "-T", f"cat > {pref} && chown {uid}:{uid} {pref} && chmod 600 {pref} && restorecon {pref}", data=data)
    finally:
        adb("unroot")
        adb("reverse", "tcp:18192", "tcp:18192")
    adb("shell", "cmd", "locale", "set-app-locales", package, "--user", "0", "--locales", "pt-BR")
    service.fail_b = True
    restart()
    click("Tv Ao Vivo")
    page = ui["wait_for"]("catalog A", lambda nodes: has(nodes, "Channel A"))
    shot("pt-channels")
    assert all(has(page, label) for label in ("Início", "Busca", "Tv Ao Vivo", "Biblioteca", "Perfil",
                                             "Canais", "Favoritos", "Recentes"))
    assert counts["failed_b"] and has(page, "Studio A")
    click("Favorito · Channel A")
    click("Favoritos")
    shot("pt-star")
    assert has(screen(), "Channel A")
    click("Favorito · Channel A")
    time.sleep(1)
    assert not has(screen(), "Channel A")
    click("Recentes")
    shot("pt-recent")
    assert not has(screen(), "Channel A")
    click("Canais")
    service.fail_b = False
    click("Todos ▾")
    shot("pt-sources")
    click("Studio B")
    click("Categoria ▾")
    click("Esportes")
    ui["wait_for"]("sports", lambda nodes: has(nodes, "Channel A") and has(nodes, "Esportes ▾"))
    shot("pt-sports")
    assert counts["sports_B"] and not counts["sports_A"]
    adb("shell", "wm", "size", "600x1335")
    time.sleep(2)
    shot("pt-narrow")
    assert has(screen(), "Esportes ▾")
    click("Mais · Studio B · TV", True)
    time.sleep(1)
    shot("pt-end")
    print(f"::notice title=TV pt-BR::observations {dict(counts)}")
    assert counts["pagination"] and not counts["stream"]


def series(show):
    with urlopen(f"https://seriesgraph.com/api/shows/{show}/season-ratings", timeout=15) as response:
        seasons = json.load(response)
    rows = next(s for s in seasons if s["season_number"] == 1)["episodes"]
    samples[show] = [next(row for row in rows if row["episode_number"] == n) for n in (1, 2)]
    ratings = [row["imdb_rating"] for row in samples[show]]
    restart()
    adb("shell", "am", "start", "-W", "-a", "android.intent.action.VIEW", "-d", f"nuvio://series/tmdb:{show}", package)
    time.sleep(10)
    for row in samples[show]:
        print(f"::notice title=Rating sample::{show} {row['tconst']} imdb={row['imdb_rating']} votes={row.get('imdb_votes')} duration={row['runtime']}")
    for i in range(4):
        nodes = screen()
        found = [rating for rating in ratings if has(nodes, str(rating))]
        print(f"::notice title=SeriesGraph::{show} expected={ratings} visible values={found}")
        shot(f"series-{show}-{i}")
        if found:
            # Anchor the gesture inside the visible episode, below its artwork.
            card = next((n for n in nodes if has([n], str(ratings[0]))), None)
            if card is not None:
                _, top, _, bottom = map(int, re.findall(r"\d+", card.attrib["bounds"]))
                y = str((top + bottom) // 2 - 40)
                adb("shell", "input", "swipe", "515", y, "40", y, "400")
                shot(f"series-{show}-next")
                # Complete the scroll to the end so the second card's date is inside the viewport.
                adb("shell", "input", "swipe", "570", y, "90", y, "320")
                if has(screen(), str(ratings[1])):
                    shot(f"series-{show}-full")
                    print(f"::notice title=Next episode::{show} second value visible={ratings[1]}")
                    return
        adb("shell", "input", "swipe", "360", "1050", "360", "620", "500")


if __name__ == "__main__":
    service = ThreadingHTTPServer(("127.0.0.1", 18192), Addon)
    threading.Thread(target=service.serve_forever, daemon=True).start()
    try:
        configure(True)
        for label, check in [("tv", tv), ("history", history), ("halo", lambda: series(52814)), ("rings", lambda: series(84773)), ("profiles", isolation)]:
            try:
                check()
            except Exception as error:
                print(f"::warning title=Guest {label}::{type(error).__name__}")
                shot(label + "-incomplete")
    finally:
        configure(False)
        service.shutdown()
