#!/usr/bin/env python3
"""Supply the public client configuration to fork debug builds without CI secrets."""

import base64
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import ZipFile


OFFICIAL_BACKEND = 'https://api.nuvio.tv'
REFERENCE_APK = (
    'https://github.com/NuvioMedia/NuvioMobile/releases/download/1.1.0-beta.4/'
    'androidApp-full-arm64-v8a-release.apk'
)
REFERENCE_SHA256 = '3d6d3292a3e1707006b492a86cd3fb748c2d4e01fc1ccc0c8167430b844c3d7b'
CLIENT_PROPERTIES = ('NUVIO_SUPABASE_URL', 'NUVIO_SUPABASE_ANON_KEY')
JWT = re.compile(rb'eyJ[A-Za-z0-9_-]*\.([A-Za-z0-9_-]+)\.[A-Za-z0-9_-]+')


def read_official_anon_key(apk: Path) -> str:
    with apk.open('rb') as stream:
        if hashlib.file_digest(stream, 'sha256').hexdigest() != REFERENCE_SHA256:
            raise ValueError('Official Nuvio Mobile APK checksum does not match')

    keys = set()
    has_backend = False
    with ZipFile(apk) as archive:
        for member in archive.namelist():
            if not re.fullmatch(r'classes\d*\.dex', member):
                continue
            dex = archive.read(member)
            has_backend |= OFFICIAL_BACKEND.encode() + b'\0' in dex
            for match in JWT.finditer(dex):
                payload = match[1]
                try:
                    claims = json.loads(base64.urlsafe_b64decode(payload + b'=' * (-len(payload) % 4)))
                except (UnicodeError, ValueError):
                    continue
                if isinstance(claims, dict) and claims.get('iss') == 'supabase' and claims.get('role') == 'anon':
                    keys.add(match[0].decode())
    if not has_backend or len(keys) != 1:
        raise ValueError('Expected one public Supabase anon key for the official Nuvio Mobile backend')
    return keys.pop()


def prepare(properties: Path) -> None:
    values = {}
    if properties.exists():
        for line in properties.read_text(encoding='latin-1').splitlines():
            match = re.match(r'^\s*(NUVIO_SUPABASE_URL|NUVIO_SUPABASE_ANON_KEY)(?:\s*[:=]\s*|\s+)(.*)$', line)
            if match:
                values[match[1]] = match[2].strip()
    provided = [bool(values.get(key)) for key in CLIENT_PROPERTIES]
    if all(provided):
        print('Using configured Nuvio Mobile authentication properties')
        return
    if any(provided):
        raise ValueError('Provide both NUVIO_SUPABASE_URL and NUVIO_SUPABASE_ANON_KEY')

    with TemporaryDirectory() as directory:
        apk = Path(directory) / 'official-nuvio.apk'
        subprocess.run([
            'curl', '--fail', '--silent', '--show-error', '--location', '--retry', '2',
            '--output', str(apk), REFERENCE_APK,
        ], check=True)
        key = read_official_anon_key(apk)

    with properties.open('a', encoding='ascii') as output:
        output.write(f'\nNUVIO_SUPABASE_URL={OFFICIAL_BACKEND}\nNUVIO_SUPABASE_ANON_KEY={key}\n')
    print('Prepared public authentication properties from the checksum-verified Nuvio Mobile APK')


if __name__ == '__main__':
    prepare(Path(sys.argv[1]))
