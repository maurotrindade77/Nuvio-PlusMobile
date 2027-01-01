"""Validate independently pinned native contents and optional signed controls."""
import hashlib
from io import BytesIO
import json
import os
from pathlib import Path
import struct
import subprocess
import sys
from zipfile import ZipFile

prefix = "lib/arm64-v8a/"
inventory = json.loads(Path(__file__).with_name("arm64-native-beta8.json").read_text())
from startup_evidence import BETA15, BETA16, BETA17, BETA18, BETA19, BETA20, BETA21, BETA22, BETA23, BETA24, BETA25, BETA26, BETA27, BETA28, BETA29, BETA29R2, BETA30, BETA31, BETA32, TRIAL

controls = {
    "beta32": (TRIAL.package(True), 192, TRIAL.digest),
    "beta31": (BETA32.package(True), 191, BETA32.digest),
    "beta30": (BETA31.package(True), 190, BETA31.digest),
    "beta29": (BETA30.package(True), 189, BETA30.digest),
    "beta29first": (BETA29R2.package(True), 188, BETA29R2.digest),
    "beta28": (BETA29.package(True), 187, BETA29.digest),
    "beta27": (BETA28.package(True), 185, BETA28.digest),
    "beta26": (BETA27.package(True), 184, BETA27.digest),
    "beta25": (BETA26.package(True), 183, BETA26.digest),
    "beta24": (BETA25.package(True), 182, BETA25.digest),
    "beta23": (BETA24.package(True), 181, BETA24.digest),
    "beta22": (BETA23.package(True), 180, BETA23.digest),
    "beta21": (BETA22.package(True), 179, BETA22.digest),
    "beta20": (BETA21.package(True), 178, BETA21.digest),
    "beta19": (BETA20.package(True), 177, BETA20.digest),
    "beta18": (BETA19.package(True), 176, BETA19.digest),
    "beta17": (BETA18.package(True), 175, BETA18.digest),
    "beta16": (BETA17.package(True), 174, BETA17.digest),
    "beta15": (BETA16.package(True), 173, BETA16.digest),
    "beta14": (BETA15.package(True), 172, BETA15.digest),
    "beta13": ("com.nuvio.plus.performance.beta13", 171, "1cb05de3bc19612fe062a3e26f0de2e40a4eee1d9d0a0ed8f474e3ed658923ab"),
    "beta12": ("com.nuvio.plus.performance.beta12", 170, "5c228b7f3a09025e3121587a331f2470c6b8dca2e4a155a5bf57243a4addbe54"),
    "beta11": ("com.nuvio.plus.performance.beta11", 169, "35bc30121a09bbe31ed084e7196a99a9197f22eea5c37633e94666c8a4be74c5"),
    "beta10": ("com.nuvio.plus.performance.beta10", 168, "8b1a16da1239fa8d64fd8d76858cdeeb526298c79a83cce878bd8dde593e7ddd"),
    "installed-reference": ("com.nuvio.plus.performance", 163, "32150f7ff25dca47c6aa3bcba0719958f0c5871294a12d321e46911d6489fe1f"),
    "beta7": ("com.nuvio.plus.performance.teste", 165, "a0be9064f9520b425681cde212610edd5a1ca0d743fe94a4cd96a0c6634665dd"),
    "beta9": ("com.nuvio.plus.performance.preview", 167, "475fb28915cd6b55614a45ceae2e5b36560456068d47a665bfaeaa62b9a4da94"),
    "beta8": ("com.nuvio.plus.performance.teste166", 166, "b60d1d69bc6e5cde4c0b062d579d1ba1c31406436f5ed107dbea4ebcc02f9910"),
}
beta8_cert = "9fb60d3cc8b1732409d00e428f14de18acd6f4056efb922fb686f8ecd92f5f32"


def digest(apk):
    with apk.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def inspect_entry(archive, name, depth=0):
    if depth > 6:
        raise ValueError("Unexpected archive nesting")
    with archive.open(name) as entry:
        prefix = entry.read(4)
        if prefix == b"\x7fELF" or name.lower().endswith(".so"):
            raise ValueError("Unexpected executable outside pinned libraries")
        if prefix == b"PK\x03\x04":
            with ZipFile(BytesIO(prefix + entry.read())) as inner:
                if len(set(inner.namelist())) != len(inner.namelist()):
                    raise ValueError("Duplicate nested entry")
                for child in inner.namelist():
                    inspect_entry(inner, child, depth+1)


def verify(apk):
    incompatible = []
    with ZipFile(apk) as archive:
        names = archive.namelist()
        if len(set(names)) != len(names):
            raise ValueError("Duplicate ZIP entries")
        if {n for n in names if n.startswith("lib/")} != {prefix + n for n in inventory}:
            raise ValueError("Missing or unexpected libraries or ABI")
        for name in names:
            if name.startswith(prefix):
                data = archive.read(name)
                if [len(data), hashlib.sha256(data).hexdigest()] != inventory[name[len(prefix):]]:
                    raise ValueError("Unreviewed native change: " + name)
                if data[:6] != b"\x7fELF\x02\x01" or struct.unpack_from("<H", data, 18)[0] != 183:
                    raise ValueError("Not ELF64 AArch64: " + name)
                phoff, = struct.unpack_from("<Q", data, 32)
                size, count = struct.unpack_from("<HH", data, 54)
                for i in range(count):
                    kind, _, offset, vaddr, _, _, _, align = struct.unpack_from("<IIQQQQQQ", data, phoff + i*size)
                    if kind == 1 and (align < 16384 or (offset - vaddr) % 16384):
                        incompatible.append(name[len(prefix):])
                        break
            else:
                inspect_entry(archive, name)
    return incompatible


def references(root):
    tools = Path(os.environ["ANDROID_HOME"]) / "build-tools/36.0.0"
    for folder, (package, version, expected) in controls.items():
        files = list((root / folder).glob("*.apk"))
        if not files:
            print(f"::warning title=Historical comparison::{folder} unavailable. No upgrade proof.")
            continue
        apk, = files
        if digest(apk) != expected:
            raise ValueError("Reference digest mismatch for " + folder)
        badging = subprocess.check_output([tools/"aapt", "dump", "badging", apk], text=True)
        assert f"name='{package}' versionCode='{version}'" in badging
        assert "native-code: 'arm64-v8a'" in badging
        certs = subprocess.check_output([tools/"apksigner", "verify", "--print-certs", apk], text=True)
        cert = next(line.split(": ")[1] for line in certs.splitlines() if "certificate SHA-256 digest:" in line)
        verify(apk)
        if folder == "beta8":
            assert cert == beta8_cert
        if folder == "beta9":
            assert cert == "d114d7ceb0de6094a160ad0582fd4b2d7b9c4b79d6f8b14d92b7d1dcace1d8c4"
        if folder == "beta10":
            assert cert == "12165e7b5dd59c69f5d99e0622fa651a2732d4105709461cfb3e38ad374c5b28"
            assert apk.stat().st_size == 68284882
        if folder == "beta11":
            assert cert == "a035a39bfefe3dded0cb3137e08312f9846bcf3e33f27a6c5d26658ab586b5b7"
            assert apk.stat().st_size == 68302734
        if folder == "beta12":
            assert apk.stat().st_size == 68364035
            assert cert == "40c80a8f525871bf75a15e547360a1f05e69ab232bf12fae8053933227da7979"
        if folder == "beta32":
            assert apk.stat().st_size == 68689371
            assert cert == "a97987988492812cfc063d4211096660681ddae2e4bb958bb680597c74eeaa48"
        if folder == "beta31":
            assert apk.stat().st_size == 68684391
            assert cert == "4a7742647e92abb26e276badf9edc26e37139580af30b6b2edefb82f56b5d671"
        if folder == "beta30":
            assert apk.stat().st_size == 68674371
            assert cert == "6faaa8beccb3f5e85c14742cd053bc66fbeae90c8085e9f6f9d64d50be3d8e1c"
        if folder == "beta29":
            assert apk.stat().st_size == 68670935
            assert cert == "333dbd133de5e42089180597a21952acfecb8cc4cef2eaa446475f59fa64e926"
        if folder == "beta29first":
            assert apk.stat().st_size == 68657167
            assert cert == "8edaaea107fa4a7b4af3213d3e5539fc0e14f0e54bcafc1339942b614eabd596"
        if folder == "beta28":
            assert apk.stat().st_size == 68653959
            assert cert == "b2467850607d7d70f58342f1b1c82b06c00481a0ff738dfe44e38cc25bdbbbda"
        if folder == "beta27":
            assert apk.stat().st_size == 68646015
            assert cert == "e51b3cefbf24e9da83600485aacf173bd730bdd642f6f4979b1c34b8398d3cb0"
        if folder == "beta26":
            assert apk.stat().st_size == 68648091
            assert cert == "645aaa4f2c7ce15caf79dd0280621c48e234940c2e0b50ae4562202663269fc5"
        if folder == "beta25":
            assert apk.stat().st_size == 68641571
            assert cert == "5ff1e802c7653640c48d99081d9a491c1a1e1885d810ec7f2510ae59dc3fa46c"
        if folder == "beta24":
            assert apk.stat().st_size == 68610559
            assert cert == "b59c417670ac66bb1fb047ecea94cb064780b5b54dfcdf12f57eec330a9750d0"
        if folder == "beta23":
            assert apk.stat().st_size == 68610711
            assert cert == "914e511b95ff685bb5cab75f981aa60ce221bb34d9cbff859a7cc2c0b459c901"
        if folder == "beta22":
            assert apk.stat().st_size == 68599235
            assert cert == "cee512f984147f550125f48f92f70f0e7dcdf9ec964e583f2a68301156c8bc4a"
        if folder == "beta21":
            assert apk.stat().st_size == 68490647
            assert cert == "f885485a2fb3747ca856632b3eac530763c3004e1f7596dbad782915b616de0d"
        if folder == "beta20":
            assert apk.stat().st_size == 68479635
            assert cert == "4c7b6dfd4e2bb32cca0bde2919215a325eba260efbbf40b6bb6772dbd499ca53"
        if folder == "beta19":
            assert apk.stat().st_size == 68469935
            assert cert == "d50ec44c841a7638180103d739645ee86d1104602ec737c055ef6dfea9df6867"
        if folder == "beta18":
            assert apk.stat().st_size == 68458771
            assert cert == "182e4965727c8edd4fa63e036e1173d9e5b65085b3e00f697f8189ee4abc81ec"
        if folder == "beta17":
            assert apk.stat().st_size == 68453943
            assert cert == "cf04e1c56d90c2b282201898d1aba119f32bb6973cb172e1cb8242f36a005d6d"
        if folder == "beta16":
            assert apk.stat().st_size == 68408091
            assert cert == "021ebe1bfdb7837b25f49c32000e37c3f96bc16eb429ddf6aca17f454773d404"
        if folder == "beta15":
            assert apk.stat().st_size == 68408479
            assert cert == "d9a5010b89954978557affa5d8fcd9fb8d566ecc0975419ea00a9d39139cd5e7"
        if folder == "beta14":
            assert apk.stat().st_size == 68395643
            assert cert == "00b6458a30a1b16f863026ad35f71d7f1643409f2794be6b9119461198359c20"
        if folder == "beta13":
            assert apk.stat().st_size == 68376675
            assert cert == "a8e9c28a70d6ffc22f2e200103b904c75e94b030f66ff41840f2e8756aa355c6"
        print(f"::notice title=Verified {folder}::{package} {version}, SHA256 {expected}, certificate {cert}")


if __name__ == "__main__":
    if sys.argv[1] == "--references":
        references(Path(os.environ["RUNNER_TEMP"]))
    elif sys.argv[1] == "--without-references":
        from tempfile import TemporaryDirectory
        with TemporaryDirectory() as root:
            assert not any((Path(root)/key).exists() for key in controls)
            verify(Path(sys.argv[2]))
            print("::notice title=Offline inventory::Pass without any historical APK")
    else:
        apk = Path(sys.argv[1])
        issues = verify(apk)
        assert not issues, issues
        print(f"::notice title=ARM64 inventory::{len(inventory)} exact matches. ELF PT_LOAD below 16 KiB: {issues}")
        print(f"::notice title=ARM64 APK::{apk.stat().st_size} bytes, SHA256 {digest(apk)}")
