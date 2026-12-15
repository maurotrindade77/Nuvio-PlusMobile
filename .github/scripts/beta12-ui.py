"""Capture the installed, signed application using the isolated CI guest."""
import os
from pathlib import Path
import runpy
import time

ui = runpy.run_path(str(Path(__file__).with_name("verify-playback-http-settings.py")))
adb, screen, has, tap = (ui[k] for k in ("adb", "screen", "has", "tap"))
output = Path(os.environ["RUNNER_TEMP"]) / "arm64-http-settings"
output.mkdir(exist_ok=True)


def capture(name):
    time.sleep(0.8)
    ui["capture"](output, name + ".png")


def open_label(label, scroll=False):
    for _ in range(7):
        nodes = screen()
        if has(nodes, label):
            tap(nodes, label)
            return
        if scroll:
            adb("shell", "input", "swipe", "320", "1090", "320", "480", "420")
        time.sleep(1)
    raise RuntimeError("Missing " + label)


def restart():
    adb("shell", "am", "force-stop", ui["PACKAGE"])
    ui["launch"]()
    time.sleep(3)


try:
    restart()
    open_label("Live TV")
    capture("tv-channels")
    open_label("Favorites")
    capture("tv-favorites")
    open_label("Recent")
    capture("tv-recent")
    adb("shell", "settings", "put", "system", "font_scale", "1.3")
    time.sleep(2)
    capture("tv-large")
    adb("shell", "settings", "put", "system", "font_scale", "1.0")
    for size, label in [("600x1335","320"), ("675x1440","360"), ("773x1520","412"),
                        ("1440x720","landscape"), ("1600x2100","tablet")]:
        adb("shell", "wm", "size", size)
        time.sleep(2)
        capture("tv-" + label)
except Exception as error:
    print("::warning title=TV evidence::" + str(error)[:120])
    capture("tv-stopped")
finally:
    adb("shell", "wm", "size", "720x1440")
    adb("shell", "settings", "put", "system", "font_scale", "1.0")

try:
    restart()
    open_label("Profile")
    capture("profile")
    open_label("Network", True)
    capture("network")
    open_label("Consumo de internet")
    for label, scope in [("Aplicativo neste celular", "uid"), ("Reproduções deste perfil", "profile")]:
        open_label(label)
        for period, name in [("Semana", "week"), ("12 meses", "rolling"), ("Este ano", "year")]:
            open_label(period)
            capture(scope + "-" + name)
    adb("shell", "input", "swipe", "320", "1180", "320", "290", "500")
    capture("history")
except Exception as error:
    print("::warning title=Usage evidence::" + str(error)[:120])
    capture("usage-stopped")
finally:
    adb("shell", "am", "force-stop", ui["PACKAGE"])
