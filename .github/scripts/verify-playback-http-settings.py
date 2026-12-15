#!/usr/bin/env python3
"""Exercise and capture the HTTP mode picker on the optimized ARM64 APK."""

from pathlib import Path
import os
import json
import re
import subprocess
import sys
import time
from xml.etree import ElementTree
from xml.sax.saxutils import escape


PACKAGE = os.environ['TRIAL_PACKAGE'] if os.getenv('SIDE_BY_SIDE') == 'true' else 'com.nuvio.plus.performance'
TITLE = 'Playback HTTP compatibility'
ALWAYS = 'Always allow'
MODES = {'Block', 'Ask each time', ALWAYS}
GUEST_ID = '5ac29056-c99e-49e6-bace-a5a6f78a9e50'


def adb(*args, data=None):
    if args not in (("root",), ("unroot",)):
        return subprocess.check_output(["adb", *args], timeout=20, input=data)
    # Restarting adbd can close the socket before the command acknowledgement.
    # Verify the new daemon's identity before continuing. Never replay UI input.
    for attempt in range(4):
        try:
            adb("wait-for-device")
            expected = args == ("root",)
            if (adb("shell", "id", "-u").strip() == b"0") == expected:
                return b""
            subprocess.check_output(["adb", *args], timeout=20)
        except subprocess.SubprocessError:
            print(f"Waiting for emulator transport after {args[0]} (attempt {attempt + 1})")
        time.sleep(2)
    adb("wait-for-device")
    if (adb("shell", "id", "-u").strip() == b"0") != expected:
        raise RuntimeError("Emulator adbd did not reach requested identity")
    return b""


def launch():
    adb('shell', 'am', 'start', '-W', '-n', f'{PACKAGE}/com.nuvio.app.launcher.AppIconDefault')


def seed_guest():
    adb('shell', 'am', 'force-stop', PACKAGE)
    data = f'/data/user/0/{PACKAGE}'
    uid = int(adb('shell', 'stat', '-c', '%u', data))
    assert uid >= 10000, 'The test app data directory has no Android app owner'
    pref = f'{data}/shared_prefs'
    adb('shell', f"mkdir -p '{pref}' && chown {uid}:{uid} '{pref}'")
    profile = {'userId': GUEST_ID, 'profiles': [{'user_id': GUEST_ID, 'profile_index': 1, 'name': 'CI Guest'}]}
    preferences = (
        ('nuvio_auth', 'anonymous_user_id', GUEST_ID),
        ('nuvio_profile_cache', 'profile_payload', json.dumps(profile)),
    )
    for filename, key, value in preferences:
        target = f'{pref}/{filename}.xml'
        xml = f'<?xml version="1.0" encoding="utf-8"?><map><string name="{key}">{escape(value)}</string></map>'
        adb('shell', '-T', f"cat > '{target}' && chown {uid}:{uid} '{target}' && chmod 600 '{target}'", data=xml.encode())
    adb('shell', 'restorecon', '-R', pref)
    adb('unroot')
    adb('wait-for-device')
    launch()


def screen():
    path = '/sdcard/nuvio-playback-http.xml'
    adb('shell', 'uiautomator', 'dump', path)
    root = ElementTree.fromstring(adb('shell', 'cat', path))
    return list(root.iter('node'))


def labels(node):
    return [node.get(key, '').strip() for key in ('text', 'content-desc')]


def has(nodes, name):
    return any(name.casefold() == label.casefold() for node in nodes for label in labels(node))


def wait_for(description, predicate):
    deadline = time.monotonic() + 50
    while time.monotonic() < deadline:
        try:
            nodes = screen()
            if predicate(nodes):
                return nodes
        except (ElementTree.ParseError, subprocess.SubprocessError):
            pass
        time.sleep(1)
    raise RuntimeError(f'{description} did not appear')


def tap(nodes, name, last=False):
    matching = [node for node in nodes if has([node], name)]
    node = matching[-1 if last else 0]
    left, top, right, bottom = map(int, re.findall(r'\d+', node.attrib['bounds']))
    adb('shell', 'input', 'tap', str((left + right) // 2), str((top + bottom) // 2))


def arrive_at_profile():
    nodes = wait_for('Profile tab for the local test guest', lambda page: has(page, 'Profile'))
    tap(nodes, 'Profile')


def open_playback():
    arrive_at_profile()
    deadline = time.monotonic() + 45
    opened_media = False
    while time.monotonic() < deadline:
        try:
            nodes = screen()
            if has(nodes, 'Playback'):
                tap(nodes, 'Playback')
                return wait_for(TITLE, lambda page: has(page, TITLE))
            if not opened_media and has(nodes, 'Media'):
                tap(nodes, 'Media')
                opened_media = True
            else:
                adb('shell', 'input', 'swipe', '350', '1100', '350', '430', '450')
        except (ElementTree.ParseError, subprocess.SubprocessError):
            pass
        time.sleep(1)
    raise RuntimeError('Playback settings did not appear')


def capture(output, name):
    (output / name).write_bytes(adb('exec-out', 'screencap', '-p'))


def main(output):
    output.mkdir(parents=True, exist_ok=True)
    seed_guest()
    nodes = open_playback()
    assert has(nodes, ALWAYS), 'Expected Always allow on a fresh installation'
    capture(output, 'http-default.png')
    tap(nodes, TITLE)
    nodes = wait_for('three HTTP modes', lambda page: all(has(page, mode) for mode in MODES))
    capture(output, 'http-modes.png')
    for choice in ('Block', 'Ask each time'):
        tap(nodes, choice)
        wait_for(choice, lambda page: has(page, TITLE) and has(page, choice) and not has(page, ALWAYS))
        adb('shell', 'am', 'force-stop', PACKAGE)
        launch()
        nodes = open_playback()
        assert has(nodes, choice), 'Explicit mode lost on restart'
        tap(nodes, TITLE)
        nodes = wait_for('mode selection', lambda page: all(has(page, mode) for mode in MODES))
    tap(nodes, ALWAYS)
    nodes = wait_for('cleartext confirmation', lambda page:
        any('HTTP media traffic is unencrypted' in label for node in page for label in labels(node)))
    capture(output, 'http-first-confirmation.png')
    tap(nodes, ALWAYS, last=True)
    wait_for('Always allow saved', lambda page: has(page, TITLE) and has(page, ALWAYS))
    adb('shell', 'am', 'force-stop', PACKAGE)
    launch()
    nodes = open_playback()
    assert has(nodes, ALWAYS), 'Always allow did not survive the force stop'
    capture(output, 'http-always-after-restart.png')
    print('::notice title=ARM64 playback HTTP settings::Always allow active before selection. Block, Ask, and Always each survived restart. Warning confirmed.')


if __name__ == '__main__':
    destination = Path(sys.argv[1])
    try:
        main(destination)
    except (AssertionError, RuntimeError, subprocess.SubprocessError) as error:
        print(f'::error title=ARM64 playback HTTP settings::{type(error).__name__}: {error}', flush=True)
        capture(destination, 'http-settings-test-stopped.png')
        raise
