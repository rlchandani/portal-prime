#!/usr/bin/env python3
"""Build the Windows to IANA time zone names (app/src/main/assets/tz/windows-zones.tsv) from pinned CLDR data. Offline.

    python3 -I tools/tz/build-windows-zones.py            # rebuild the asset and its notice
    python3 -I tools/tz/build-windows-zones.py --check    # fail unless the committed files are what the input builds

Outlook and Exchange name zones their own way ("Pacific Standard Time"). Unicode CLDR's windowsZones says which IANA zone
each one is; this keeps the world default (territory 001). The input is tools/tz/cldr/windowsZones-<release>.xml with its
LICENSE (Unicode License v3), checked against tools/tz/cldr/SHA256SUMS. To move to a new release, replace both files from
https://github.com/unicode-org/cldr/tree/release-<release> (common/supplemental/windowsZones.xml and LICENSE), rewrite
SHA256SUMS and run this. Build the tzdata asset first: every zone named here must be in it.
"""
import argparse
import hashlib
import pathlib
import re
import struct
import sys
import xml.etree.ElementTree as ET

HERE = pathlib.Path(__file__).resolve().parent
ASSETS = HERE.parent.parent / "app/src/main/assets/tz"
INDEX_ENTRY = 52
NAME_BYTES = 40


def inputs() -> tuple[str, bytes, str]:
    """The CLDR release, its windowsZones.xml and its licence, or exit when a checksum is wrong."""
    release, xml, licence = "", b"", ""
    for line in (HERE / "cldr/SHA256SUMS").read_text().splitlines():
        digest, name = line.split()
        body = (HERE / "cldr" / name).read_bytes()
        if hashlib.sha256(body).hexdigest() != digest:
            sys.exit(f"{name}: checksum does not match SHA256SUMS")
        if name == "LICENSE":
            licence = body.decode()
        else:
            release, xml = re.fullmatch(r"windowsZones-([\d.]+)\.xml", name).group(1), body
    if not (release and xml and licence):
        sys.exit("SHA256SUMS must list windowsZones-<release>.xml and LICENSE")
    return release, xml, licence


def shipped_ids() -> set[str]:
    data = (ASSETS / "tzdata").read_bytes()
    index, start = struct.unpack(">2i", data[12:20])
    return {data[at:at + NAME_BYTES].rstrip(b"\0").decode() for at in range(index, start, INDEX_ENTRY)}


def table(release: str, xml: bytes) -> str:
    zones = ET.fromstring(xml).find("windowsZones/mapTimezones")
    known = shipped_ids()
    rows = {}
    for entry in zones.iter("mapZone"):
        if entry.get("territory") != "001":
            continue
        windows, iana = entry.get("other"), entry.get("type")
        if windows in rows or iana not in known or "\t" in windows:
            sys.exit(f"{windows}: listed twice, or {iana} is not in the tzdata asset")
        rows[windows] = iana
    head = f"# Unicode CLDR {release} windowsZones (Windows {zones.get('otherVersion')}). See NOTICE.txt.\n"
    return head + "".join(f"{name}\t{rows[name]}\n" for name in sorted(rows))


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--check", action="store_true", help="compare with the committed files instead of writing them")
    check = parser.parse_args().check
    release, xml, licence = inputs()
    built = {
        "windows-zones.tsv": table(release, xml),
        "NOTICE.txt": "tzdata: IANA Time Zone Database, public domain.\n\n"
        f"windows-zones.tsv: made from Unicode CLDR {release} (windowsZones.xml), under this licence:\n\n{licence}",
    }
    for name, text in built.items():
        path = ASSETS / name
        if check and (not path.exists() or path.read_text() != text):
            sys.exit(f"{path} is not what the pinned input builds")
        if not check:
            path.write_text(text)
    body = built["windows-zones.tsv"].encode()
    print(f"CLDR {release}: {body.count(b'\n') - 1} zones, {len(body)} bytes, sha256 {hashlib.sha256(body).hexdigest()}")


if __name__ == "__main__":
    main()
