#!/usr/bin/env python3
"""Exercise and capture the HTTP mode picker on the optimized ARM64 APK."""

from pathlib import Path
import re
import subprocess
import sys
import time
from xml.etree import ElementTree


PACKAGE = 'com.nuvio.plus.performance'
TITLE = 'Playback HTTP compatibility'
ALWAYS = 'Always allow'
MODES = {'Block', 'Ask each time', ALWAYS}


def adb(*args):
    return subprocess.check_output(['adb', *args], timeout=20)


def screen():
    path = '/sdcard/nuvio-playback-http.xml'
    adb('shell', 'uiautomator', 'dump', path)
    root = ElementTree.fromstring(adb('shell', 'cat', path))
    return list(root.iter('node'))


def label(node):
    return (node.get('text') or node.get('content-desc') or '').strip()


def has(nodes, name):
    return any(label(node).casefold() == name.casefold() for node in nodes)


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
    matching = [node for node in nodes if label(node).casefold() == name.casefold()]
    node = matching[-1 if last else 0]
    left, top, right, bottom = map(int, re.findall(r'\d+', node.attrib['bounds']))
    adb('shell', 'input', 'tap', str((left + right) // 2), str((top + bottom) // 2))


def arrive_at_profile():
    nodes = wait_for('guest login or tab bar', lambda page:
        has(page, 'Profile') or has(page, 'Continue Without Account'))
    if not has(nodes, 'Profile'):
        tap(nodes, 'Continue Without Account')
        nodes = wait_for('Profile tab', lambda page: has(page, 'Profile'))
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
    nodes = open_playback()
    assert has(nodes, 'Ask each time'), 'The initial mode must ask each playback'
    tap(nodes, TITLE)
    nodes = wait_for('three HTTP modes', lambda page: MODES <= {label(node) for node in page})
    capture(output, 'http-modes.png')
    tap(nodes, ALWAYS)
    nodes = wait_for('cleartext confirmation', lambda page:
        any('HTTP media traffic is unencrypted' in label(node) for node in page))
    capture(output, 'http-first-confirmation.png')
    tap(nodes, ALWAYS, last=True)
    wait_for('Always allow saved', lambda page: has(page, TITLE) and has(page, ALWAYS))
    adb('shell', 'am', 'force-stop', PACKAGE)
    adb('shell', 'am', 'start', '-W', '-n', f'{PACKAGE}/com.nuvio.app.launcher.AppIconDefault')
    nodes = open_playback()
    assert has(nodes, ALWAYS), 'Always allow did not survive the force stop'
    capture(output, 'http-always-after-restart.png')
    print('::notice title=ARM64 playback HTTP settings::All three modes visible, warning confirmed, and Always allow persisted after restart.')


if __name__ == '__main__':
    main(Path(sys.argv[1]))
