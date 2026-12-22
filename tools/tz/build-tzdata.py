#!/usr/bin/env python3
"""Build the app's time zone rules (app/src/main/assets/tz/tzdata) from the pinned IANA release. Works offline.

    python3 -I tools/tz/build-tzdata.py            # rebuild the asset
    python3 -I tools/tz/build-tzdata.py --check    # fail unless the committed asset is what the inputs build

Inputs are tools/tz/tzdata<release>.tar.gz and tzcode<release>.tar.gz, checked against tools/tz/SHA256SUMS. IANA's own
compiler (zic, from tzcode; needs a C compiler) makes slim TZif files (RFC 9636), one per zone id including the old
spellings. They are packed in Android's own tzdata layout, so existing readers understand the result:

    header   "tzdata<release>\\0", then big-endian offsets of the index, the data and the zone table
    index    per id, sorted: 40-byte name, offset in the data, length, 0
    data     the TZif files, each distinct one once
    table    IANA's zone.tab without its comments (which country each zone is in)

To move to a new release: download both files and their .asc signatures from https://data.iana.org/time-zones/releases/,
check the signatures, replace the two files, rewrite SHA256SUMS, run this, then rebuild the test's expected offsets with
ZoneOffsetsFixture.java. The tz database is in the public domain (LICENSE inside both files).
"""
import argparse
import hashlib
import pathlib
import re
import struct
import subprocess
import sys
import tarfile
import tempfile

HERE = pathlib.Path(__file__).resolve().parent
ASSET = HERE.parent.parent / "app/src/main/assets/tz/tzdata"
# IANA's default data set ("main"), as its Makefile lists it.
SOURCES = ["africa", "antarctica", "asia", "australasia", "europe", "northamerica", "southamerica", "etcetera", "backward"]
NAME_BYTES = 40


def verified_inputs() -> dict:
    """The two pinned archives by kind, or exit when a checksum is wrong."""
    found = {}
    for line in (HERE / "SHA256SUMS").read_text().splitlines():
        digest, name = line.split()
        path = HERE / name
        if hashlib.sha256(path.read_bytes()).hexdigest() != digest:
            sys.exit(f"{name}: checksum does not match SHA256SUMS")
        kind, release = re.fullmatch(r"(tzdata|tzcode)(\d{4}[a-z]+)\.tar\.gz", name).groups()
        found[kind] = (path, release)
    if set(found) != {"tzdata", "tzcode"} or found["tzdata"][1] != found["tzcode"][1]:
        sys.exit("SHA256SUMS must list tzdata and tzcode of one release")
    return found


def compile_zones(work: pathlib.Path, inputs: dict) -> pathlib.Path:
    for path, _ in inputs.values():
        with tarfile.open(path) as archive:
            archive.extractall(work, filter="data")
    subprocess.run(["make", "-s", "zic"], cwd=work, check=True, stdout=subprocess.DEVNULL)
    out = work / "out"
    subprocess.run(["./zic", "-b", "slim", "-d", str(out), *SOURCES], cwd=work, check=True)
    return out


def pack(release: str, zones: pathlib.Path, table: str) -> bytes:
    index, data, placed = b"", b"", {}
    for path in sorted((p for p in zones.rglob("*") if p.is_file()), key=lambda p: p.relative_to(zones).as_posix()):
        name = path.relative_to(zones).as_posix().encode("ascii")
        body = path.read_bytes()
        if len(name) >= NAME_BYTES or not body.startswith(b"TZif"):
            sys.exit(f"{name}: cannot be packed")
        if body not in placed:
            placed[body] = len(data)
            data += body
        index += name.ljust(NAME_BYTES, b"\0") + struct.pack(">3i", placed[body], len(body), 0)
    tab = "".join(l + "\n" for l in table.splitlines() if l and not l.startswith("#")).encode()
    start = 12 + 12
    version = f"tzdata{release}".encode().ljust(12, b"\0")
    if len(version) != 12:
        sys.exit("release name too long for the header")
    return version + struct.pack(">3i", start, start + len(index), start + len(index) + len(data)) + index + data + tab


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--check", action="store_true", help="compare with the committed asset instead of writing it")
    check = parser.parse_args().check
    inputs = verified_inputs()
    release = inputs["tzdata"][1]
    with tempfile.TemporaryDirectory() as tmp:
        work = pathlib.Path(tmp)
        zones = compile_zones(work, inputs)
        built = pack(release, zones, (work / "zone.tab").read_text())
    summary = f"tzdata {release}: {len(built)} bytes, sha256 {hashlib.sha256(built).hexdigest()}"
    if check:
        if not ASSET.exists() or ASSET.read_bytes() != built:
            sys.exit(f"{ASSET} is not what the pinned inputs build ({summary})")
    else:
        ASSET.parent.mkdir(parents=True, exist_ok=True)
        ASSET.write_bytes(built)
    print(summary)


if __name__ == "__main__":
    main()
