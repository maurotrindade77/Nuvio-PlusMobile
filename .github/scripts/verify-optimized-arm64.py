"""Compare signed ARM64 package contents to the validated universal APK."""
import hashlib
import sys
from pathlib import Path
from zipfile import ZipFile

ABI = "arm64-v8a"
ARM64_PREFIX = f"lib/{ABI}/"


def sha256(stream):
    return hashlib.file_digest(stream, "sha256").hexdigest()


def native_entries(archive):
    entries = [
        entry.filename for entry in archive.infolist()
        if entry.filename.startswith("lib/") and not entry.is_dir()
    ]
    if len(set(entries)) != len(entries):
        raise ValueError("Duplicate native entries in APK")
    return set(entries)


def main():
    apk, universal = map(Path, sys.argv[1:])
    with ZipFile(apk) as candidate, ZipFile(universal) as reference:
        entries = native_entries(candidate)
        if not entries or any(not item.startswith(ARM64_PREFIX) for item in entries):
            raise ValueError("The APK must contain only arm64-v8a native entries")
        expected = {item for item in native_entries(reference) if item.startswith(ARM64_PREFIX)}
        if entries != expected:
            raise ValueError(f"Native libraries differ. Missing: {sorted(expected - entries)}. Extra: {sorted(entries - expected)}")
        for name in sorted(entries):
            with candidate.open(name) as library, reference.open(name) as original:
                digest = sha256(library)
                if digest != sha256(original):
                    raise ValueError(f"ARM64 library differs from the validated APK: {name}")
                print(f"{digest}  {name}")

    size = apk.stat().st_size
    reference_size = universal.stat().st_size
    with apk.open("rb") as file:
        digest = sha256(file)
    print(f"::notice title=ARM64 native libraries::{len(entries)} entries match the validated universal APK byte for byte.")
    print(f"::notice title=ARM64 APK sizes::ARM64 APK {size} bytes. Validated universal APK {reference_size} bytes.")
    print(f"::notice title=ARM64 APK SHA-256::{digest}")


if __name__ == "__main__":
    main()
