"""A private multi-episode torrent with a single web seed on the emulator host."""
import hashlib
from pathlib import Path
import sys


def bencode(value):
    if isinstance(value, int):
        return b'i%d' % value + b'e'
    if isinstance(value, dict):
        return b'd' + b''.join(bencode(k) + bencode(value[k]) for k in sorted(value)) + b'e'
    if isinstance(value, list):
        return b'l' + b''.join(map(bencode, value)) + b'e'
    if isinstance(value, str):
        value = value.encode()
    return b'%d:' % len(value) + value


root = Path(sys.argv[1])
files = [root / 'hevc.mkv', root / ('low.mkv' if len(sys.argv) > 2 else 'main10.mkv')]
length = 256 * 1024
pieces = bytearray()
pending = b''
for file in files:
    with file.open("rb") as stream:
        while block := stream.read(length - len(pending)):
            pending += block
            if len(pending) == length:
                pieces.extend(hashlib.sha1(pending).digest())
                pending = b''
if pending:
    pieces.extend(hashlib.sha1(pending).digest())
torrent = {'url-list': ['http://10.0.2.2:18080/seed/'], 'info': {
    'files': [{'length': f.stat().st_size, 'path': [f.name]} for f in files],
    'name': 'episodes', 'private': 1, 'piece length': length, 'pieces': bytes(pieces)}}
(root / 'episodes.torrent').write_bytes(bencode(torrent))
