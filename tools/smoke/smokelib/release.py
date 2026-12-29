"""The latest *official* Hearthpane release (GitHub "Latest", never a prerelease) and its manifest."""

import json
import re
import subprocess
from dataclasses import dataclass
from datetime import datetime
from functools import cached_property

from . import PACKAGE

MANIFEST_ASSET = "hearthpane-latest.json"
TAG_PREFIX = "hearthpane-v"
LIST_LIMIT = 200
NOT_FOUND = "release not found"  # gh's whole message for a tag without a release
VERSION = re.compile(r"^\d+(\.\d+)*$")
SHA256 = re.compile(r"^[0-9a-f]{64}$")


@dataclass(frozen=True)
class Release:
    tag: str
    version_code: int
    version_name: str
    sha256: str


class ReleaseError(Exception):
    pass


class ReleaseMissing(ReleaseError):
    """GitHub answered, and has no such release (deleted, or never published)."""


def _gh(args, timeout=60):
    try:
        p = subprocess.run(["gh", *args], capture_output=True, text=True, timeout=timeout)
    except (OSError, subprocess.TimeoutExpired) as e:
        raise ReleaseError(f"gh failed: {type(e).__name__}") from None
    if p.returncode != 0 and p.stderr.strip() == NOT_FOUND:
        raise ReleaseMissing(NOT_FOUND)
    if p.returncode != 0:
        raise ReleaseError(f"gh {args[0]} {args[1]} failed (rc {p.returncode})")
    return p.stdout


def latest(repo):
    meta = json.loads(_gh(["release", "view", "--repo", repo, "--json", "tagName,isPrerelease,isDraft"]))
    if meta.get("isPrerelease") or meta.get("isDraft"):
        raise ReleaseError("the latest release is not an official release")
    tag = meta["tagName"]
    return _manifest(repo, tag)


def _manifest(repo, tag):
    return parse_manifest(tag, _gh(["release", "download", tag, "--repo", repo, "-p", MANIFEST_ASSET, "-O", "-"]))


def parse_manifest(tag, text):
    """Validated manifest fields (schema 1). Raises ReleaseError on anything unexpected."""
    try:
        m = json.loads(text)
        code, name, sha = int(m["versionCode"]), str(m["versionName"]), str(m["sha256"]).lower()
    except (ValueError, KeyError, TypeError):
        raise ReleaseError("release manifest unreadable") from None
    if m.get("packageName") != PACKAGE or not SHA256.match(sha) or code <= 0:
        raise ReleaseError("release manifest failed validation")
    return Release(tag, code, name, sha)


def _order(version_name):
    """1.390 -> (1, 390), or None when it isn't a plain version."""
    return tuple(map(int, version_name.split("."))) if VERSION.match(version_name) else None


class Published:
    """Every official release still on GitHub. Asked only when a Portal isn't on the latest one."""

    def __init__(self, repo):
        self._repo = repo

    @cached_property
    def _dates(self):
        listed = json.loads(_gh(["release", "list", "--repo", self._repo, "--limit", str(LIST_LIMIT),
                                 "--json", "tagName,publishedAt,isPrerelease,isDraft"]))
        official = [r for r in listed if not (r["isPrerelease"] or r["isDraft"])]
        orders = ((_order(r["tagName"].removeprefix(TAG_PREFIX)), r["publishedAt"]) for r in official)
        return {order: datetime.strptime(at, "%Y-%m-%dT%H:%M:%S%z") for order, at in orders if order}

    def first_after(self, version_name):
        """When the first release newer than [version_name] came out, or None. That one may be deleted itself."""
        installed = _order(version_name)
        newer = [order for order in self._dates if installed and order > installed]
        return self._dates[min(newer)] if newer else None

    def manifest(self, version_name):
        """The release of that one version. Raises ReleaseMissing when GitHub doesn't have it (any more)."""
        return _manifest(self._repo, TAG_PREFIX + version_name)
