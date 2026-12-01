#!/usr/bin/env python3
"""Compare Android frame stats with identical guest profiles and a local catalog."""

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import re
import shlex
import struct
import subprocess
import sys
import threading
import time
from xml.etree import ElementTree
from xml.sax.saxutils import escape
import zlib


PACKAGE = 'com.nuviodebug.com'
USER_ID = '5ac29056-c99e-49e6-bace-a5a6f78a9e50'
TABS = ('Home', 'Search', 'Library', 'Profile')


def adb(*args, data=None, timeout=90):
    result = subprocess.run(['adb', *args], input=data, text=True, stdout=subprocess.PIPE, timeout=timeout)
    if result.returncode:
        raise RuntimeError(f'adb {args[0]} failed: {result.stdout.strip()}')
    return result.stdout.strip()


def seed_preference(name, key, value):
    xml = f'<?xml version="1.0" encoding="utf-8"?><map><string name="{key}">{escape(value)}</string></map>'
    command = f'mkdir -p shared_prefs && cat >shared_prefs/{name}.xml'
    adb('shell', '-T', f'run-as {PACKAGE} sh -c {shlex.quote(command)}', data=xml)


def seed_profile(port):
    profile = {'userId': USER_ID, 'profiles': [{'user_id': USER_ID, 'profile_index': 1, 'name': 'Benchmark'}]}
    items = [
        {'id': f'tt{1000000 + i}', 'type': 'movie', 'name': f'Benchmark {(i * 73) % 7919:04d}',
         'savedAtEpochMs': i, 'releaseInfo': str(1970 + i % 50), 'genres': [('Action', 'Drama')[i % 2]],
         'poster': f'http://127.0.0.1:{port}/poster/{i % 40}.png'}
        for i in range(2400)
    ]
    now_ms = int(time.time() * 1000)
    entries = [
        {'contentType': 'series', 'parentMetaId': f'tt{2000000 + i // 20}', 'parentMetaType': 'series',
         'videoId': f'tt{2000000 + i // 20}:1:{i % 20 + 1}', 'title': f'Benchmark Series {i // 20}',
         'seasonNumber': 1, 'episodeNumber': i % 20 + 1, 'lastPositionMs': 180000 if i % 20 == 19 else 1800000,
         'durationMs': 1800000, 'lastUpdatedEpochMs': now_ms - i * 1000}
        for i in range(1600)
    ]
    seed_preference('nuvio_auth', 'anonymous_user_id', USER_ID)
    seed_preference('nuvio_profile_cache', 'profile_payload', json.dumps(profile))
    seed_preference('nuvio_addons', 'installed_manifest_urls_1', f'http://127.0.0.1:{port}/manifest.json')
    seed_preference('nuvio_library', 'library_payload_1', json.dumps({'items': items}))
    seed_preference('nuvio_library_display_settings', 'library_display_settings_payload_1',
                    json.dumps({'layout_mode': 'VERTICAL', 'sort_option': 'TITLE_ASC'}))
    seed_preference('nuvio_watch_progress', 'watch_progress_payload_1', json.dumps({'entries': entries}))


def catalog_server():
    def png_chunk(kind, data):
        return struct.pack('>I', len(data)) + kind + data + struct.pack('>I', zlib.crc32(kind + data))

    poster = (b'\x89PNG\r\n\x1a\n' + png_chunk(b'IHDR', struct.pack('>IIBBBBB', 360, 540, 8, 2, 0, 0, 0))
              + png_chunk(b'IDAT', zlib.compress((b'\0' + b'\x29\x44\x63' * 360) * 540)) + png_chunk(b'IEND', b''))

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            host = f'http://127.0.0.1:{self.server.server_port}'
            if self.path == '/manifest.json':
                data = {'id': 'nuvio.navigation.fixture', 'name': 'Benchmark catalog', 'version': '1.0.0',
                        'resources': ['catalog'], 'types': ['movie'],
                        'catalogs': [{'id': f'bench-{i}', 'type': 'movie', 'name': f'Benchmark Row {i}'} for i in range(8)]}
            elif self.path.startswith('/catalog/movie/'):
                data = {'metas': [{'id': f'tt{3000000 + i}', 'name': f'Benchmark Film {i}', 'type': 'movie',
                                   'poster': f'{host}/poster/{i}.png'} for i in range(40)]}
            elif self.path.startswith('/poster/'):
                self.send_response(200)
                self.send_header('Content-Type', 'image/png')
                self.send_header('Content-Length', str(len(poster)))
                self.end_headers()
                self.wfile.write(poster)
                return
            else:
                self.send_error(404)
                return
            payload = json.dumps(data).encode()
            self.send_response(200)
            self.send_header('Content-Type', 'application/json')
            self.send_header('Content-Length', str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

        def log_message(self, *_):
            pass

    return ThreadingHTTPServer(('127.0.0.1', 0), Handler)


def nodes_when(predicate, label):
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        try:
            adb('shell', 'uiautomator', 'dump', '/sdcard/nuvio-benchmark.xml', timeout=12)
            xml = adb('shell', 'cat', '/sdcard/nuvio-benchmark.xml', timeout=5)
            nodes = list(ElementTree.fromstring(xml).iter('node'))
            if predicate(nodes):
                return nodes
        except (subprocess.TimeoutExpired, RuntimeError, ElementTree.ParseError):
            pass
        time.sleep(1)
    raise RuntimeError(f'{label} did not appear on the test screen')


def measure(apk, port):
    adb('install', '--no-streaming', str(apk), timeout=180)
    seed_profile(port)
    try:
        adb('shell', 'am', 'start', '-W', '-n', f'{PACKAGE}/com.nuvio.app.MainActivity')
        nodes = nodes_when(lambda values: all(any(n.get('content-desc') == tab for n in values) for tab in TABS), 'Home tab bar')
        positions = {}
        for tab in TABS:
            bounds = next(n.get('bounds') for n in nodes if n.get('content-desc') == tab)
            x1, y1, x2, y2 = map(int, re.findall(r'\d+', bounds))
            positions[tab] = (str((x1 + x2) // 2), str((y1 + y2) // 2))
        size = adb('shell', 'wm', 'size').splitlines()[-1].split(': ', 1)[1]
        width, height = map(int, size.split('x'))
        x = str(width // 2)
        top = str(height // 4)
        bottom = str(height * 3 // 4)
        adb('shell', 'dumpsys', 'gfxinfo', PACKAGE, 'reset')
        for iteration in range(3):
            for tab in ('Home', 'Search', 'Library', 'Profile'):
                adb('shell', 'input', 'tap', *positions[tab])
                time.sleep(0.8)
                if tab == 'Library' and iteration == 0:
                    nodes_when(lambda values: any(
                        any((n.get(field) or '').startswith('Benchmark 0') for field in ('text', 'content-desc'))
                        for n in values
                    ), 'Seeded library')
                # Return to the same scroll position for every pass.
                adb('shell', 'input', 'swipe', x, bottom, x, top, '400')
                adb('shell', 'input', 'swipe', x, top, x, bottom, '400')
        stats = adb('shell', 'dumpsys', 'gfxinfo', PACKAGE)
        frames = re.search(r'Total frames rendered: (\d+)', stats)
        janky = re.search(r'Janky frames: (\d+)', stats)
        p95 = re.search(r'95th percentile: (\d+)ms', stats)
        if not all((frames, janky, p95)) or int(frames[1]) == 0:
            raise RuntimeError('Android did not return usable frame statistics')
        return f'{frames[1]} frames, {janky[1]} janky, 95th percentile {p95[1]} ms'
    finally:
        adb('uninstall', PACKAGE)


def compare(previous, current):
    if not previous.is_file():
        raise RuntimeError('The previously tested APK was unavailable.')
    with catalog_server() as server:
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        port = server.server_port
        try:
            adb('reverse', f'tcp:{port}', f'tcp:{port}')
            for label, apk in [('Before', previous), ('After', current)]:
                print(f'::notice title=Navigation benchmark {label}::{measure(apk, port)}', flush=True)
        finally:
            server.shutdown()


if __name__ == '__main__':
    try:
        compare(*map(Path, sys.argv[1:]))
    except Exception as error:
        message = str(error).replace('%', '%25').replace('\r', '%0D').replace('\n', '%0A')
        print(f'::warning title=Navigation benchmark unavailable::{message}', flush=True)
        raise
