"""A Portal that waits some days before a new release is behind on purpose."""

import os
import sys
import json
import unittest
from datetime import datetime, timedelta, timezone
from types import SimpleNamespace
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from smokelib import release  # noqa: E402
from smokelib.checks import common, fleet_api, version  # noqa: E402
from smokelib.model import FAIL, PASS, SKIP  # noqa: E402

PORTAL = SimpleNamespace(name="A")
NEW, OLD = 384, 383


def state(**changes):
    ota = {"installed": {"versionCode": OLD, "versionName": "1.390"}, "status": "available", "error": None,
           "retry": None, "devMode": False, "waitingFor": "release_wait",
           "wait": {"days": 3, "next": {"versionCode": NEW, "versionName": "1.391"}, "leftMs": 7_200_000}}
    return {**ota, **changes}


def context(ota, installed=OLD, missed=timedelta(days=1), own_sha="cd" * 32, own_code=None,
            offset_h=0, clock_known=True):
    """[missed]: how long ago the first release this Portal doesn't have came out; None when there is none.
    [own_sha], [own_code]: what the manifest of the installed version says. The APK on the Portal is cdcd..."""
    reply = SimpleNamespace(ok=True, text="", body={"ok": True, "ota": ota})
    facts = SimpleNamespace(info={"app": {"versionCode": installed, "versionName": "x"}}, apk_path="/a/base.apk", adb=False,
                            utc_offset_s=offset_h * 3600, clock_known=clock_known)
    return SimpleNamespace(
        release=SimpleNamespace(version_code=NEW, version_name="1.391", sha256="ab" * 32),
        published=SimpleNamespace(
            manifest=lambda name: SimpleNamespace(version_code=own_code or installed, version_name=name, sha256=own_sha),
            first_after=lambda name: None if missed is None else common.utc_now() - missed),
        facts=lambda device: facts,
        fleet=SimpleNamespace(raw=lambda device, method, path: reply, sha256_of=lambda device, path: ("cd" * 32, 1)))


def ota_status(ota, **portal):
    return next(r for r in fleet_api.ota_status(context(ota, **portal), PORTAL) if r.check == "ota.status")


class ReleaseWaitTest(unittest.TestCase):
    def test_waiting_is_accepted_and_said(self):
        got = ota_status(state())
        self.assertEqual(PASS, got.status)
        self.assertIn("waiting (3 day wait, 2.0 h left)", got.detail)

    def test_real_problems_still_fail_while_waiting(self):
        for bad in ({"error": {"code": "network"}}, {"retry": {"failures": 1}}, {"devMode": True}, {"status": "failed"},
                    {"installed": {"versionCode": NEW + 1}}):
            with self.subTest(bad):
                self.assertEqual(FAIL, ota_status(state(**bad)).status)

    def test_anything_else_is_not_a_wait(self):
        for other in ({"waitingFor": "install_window"}, {"waitingFor": None}, {"wait": None},
                      {"wait": {"days": 3, "leftMs": 0}}, {"wait": {"days": 3}}, {"wait": {"days": 3, "leftMs": True}}):
            with self.subTest(other):
                self.assertEqual(FAIL, ota_status(state(**other)).status)
                self.assertEqual(FAIL, version.installed_version(context(state(**other)), PORTAL)[0].status)

    def test_an_up_to_date_portal_passes_as_before(self):
        now = state(installed={"versionCode": NEW}, status="up_to_date", waitingFor=None, wait=None)
        self.assertEqual("up_to_date, retry null, error null", ota_status(now).detail)
        self.assertEqual(PASS, ota_status(now).status)

    def test_the_older_version_is_accepted_only_while_waiting(self):
        got = version.installed_version(context(state()), PORTAL)[0]
        self.assertEqual(PASS, got.status)
        self.assertIn("waiting", got.detail)

    def test_an_older_apk_is_compared_with_its_own_manifest(self):
        got = version.apk_sha(context(state()), PORTAL)[0]
        self.assertEqual(PASS, got.status)
        self.assertIn("== manifest cdcdcdcdcdcd", got.detail)
        for other in ({"own_sha": "ef" * 32}, {"own_code": OLD - 1}):
            with self.subTest(other):
                self.assertEqual(FAIL, version.apk_sha(context(state(), **other), PORTAL)[0].status)

    def test_an_apk_whose_release_was_deleted_is_skipped(self):
        def outcome(error, **portal):
            ctx = context(state(), **portal)
            ctx.published.manifest = mock.Mock(side_effect=error)
            return version.apk_sha(ctx, PORTAL)[0]
        got = outcome(release.ReleaseMissing("gone"))
        self.assertEqual(SKIP, got.status)
        self.assertIn("no longer on GitHub", got.detail)
        with self.assertRaises(release.ReleaseError, msg="run_check makes this a FAIL"):
            outcome(release.ReleaseError("gh failed"))
        self.assertEqual(FAIL, outcome(release.ReleaseMissing("gone"), installed=None).status, "/info wasn't readable")

    def test_the_newest_apk_is_compared_with_the_newest_manifest(self):
        self.assertEqual(FAIL, version.apk_sha(context(state(), installed=NEW), PORTAL)[0].status)

    def test_a_wait_explains_only_releases_younger_than_itself(self):
        for missed, want in ((timedelta(days=3, hours=6), PASS), (timedelta(days=3, hours=13), FAIL),
                             (timedelta(days=14), FAIL), (None, FAIL)):
            with self.subTest(missed):
                self.assertEqual(want, ota_status(state(), missed=missed).status)
                self.assertEqual(want, version.installed_version(context(state(), missed=missed), PORTAL)[0].status)

    def test_a_version_newer_than_the_release_is_never_a_wait(self):
        got = version.installed_version(context(state(), installed=NEW + 1), PORTAL)[0]
        self.assertEqual(FAIL, got.status)


def ended(**changes):
    """The wait is over; the Portal is waiting for a moment to install."""
    return state(**{"waitingFor": "install_window", "wait": {**state()["wait"], "leftMs": 0}, **changes})


def utc(day, hour, minute=0):
    return datetime(2026, 12, day, hour, minute, tzinfo=timezone.utc)


class WaitOverTest(unittest.TestCase):
    """[wait_end] is the latest end: the release came out 3 days (the wait) and 12 h (to notice it) before."""

    def check(self, now, wait_end, want, ota=None, **portal):
        ota = ota or ended()
        with mock.patch.object(common, "utc_now", return_value=now):
            missed = now - (wait_end - timedelta(days=3, hours=12))
            self.assertEqual(want, ota_status(ota, missed=missed, **portal).status)
            got = version.installed_version(context(ota, missed=missed, **portal), PORTAL)[0]
            self.assertEqual(want, got.status)
        return got

    def test_accepted_until_the_first_window_after_the_wait_and_its_margin(self):
        for name, wait_end, last in (
                ("just before the window", utc(20, 1, 50), utc(20, 5, 30)),
                ("inside it", utc(20, 3), utc(20, 5, 30)),
                ("inside it, two ticks left", utc(20, 4, 30), utc(20, 5, 30)),
                ("inside it, too late to use it", utc(20, 4, 31), utc(21, 5, 30)),
                ("after it", utc(20, 5, 10), utc(21, 5, 30)),
                ("before midnight", utc(20, 23, 50), utc(21, 5, 30))):
            with self.subTest(name):
                self.check(wait_end, wait_end, PASS)
                self.check(last, wait_end, PASS)
                self.check(last + timedelta(minutes=1), wait_end, FAIL)

    def test_the_window_is_in_the_portals_own_time(self):
        # 02:00-05:00 is 10:00-13:00 UTC at -8 h, and 21:00-00:00 UTC, over midnight, at +5 h.
        for offset_h, last in ((-8, utc(20, 13, 30)), (5, utc(21, 0, 30))):
            with self.subTest(offset_h):
                self.check(last, utc(20, 6), PASS, offset_h=offset_h)
                self.check(last + timedelta(minutes=1), utc(20, 6), FAIL, offset_h=offset_h)

    def test_this_macs_time_stands_in_for_an_unknown_portal_clock(self):
        with mock.patch.object(common, "mac_offset", return_value=timedelta(hours=-8)):
            self.check(utc(20, 13, 30), utc(20, 6), PASS, clock_known=False)
            self.check(utc(20, 13, 31), utc(20, 6), FAIL, clock_known=False)

    def test_what_holds_an_install_back_is_accepted_and_said(self):
        for ota in (ended(waitingFor="music"), ended(waitingFor="recent_touch"), ended(waitingFor=None),
                    ended(waitingFor=None, status="downloading")):
            with self.subTest(ota):
                self.assertIn("3 day wait over", self.check(utc(20, 12), utc(20, 11), PASS, ota).detail)

    def test_a_portal_that_does_not_simply_wait_fails(self):
        for bad in ({"error": {"code": "download"}}, {"retry": {"failures": 1}}, {"status": "failed"},
                    {"waitingFor": "release_wait"}, {"wait": {"days": 3, "next": None, "leftMs": 0}},
                    {"wait": {**state()["wait"], "leftMs": False}}):
            with self.subTest(bad):
                self.check(utc(20, 12), utc(20, 11), FAIL, ended(**bad))


class PublishedTest(unittest.TestCase):
    LISTED = [{"tagName": tag, "publishedAt": f"2026-12-{day}T10:00:00Z", "isPrerelease": pre, "isDraft": False}
              for tag, day, pre in (("hearthpane-v1.391", 29, False), ("hearthpane-v1.390", 28, False),
                                    ("hearthpane-v1.389", 27, True), ("hearthpane-v1.99", 10, False), ("tools", 9, False))]

    def first_after(self, name):
        with mock.patch.object(release, "_gh", return_value=json.dumps(self.LISTED)):
            return release.Published("o/r").first_after(name)

    def test_the_first_official_release_after_the_installed_one(self):
        self.assertEqual(datetime(2026, 12, 29, 10, tzinfo=timezone.utc), self.first_after("1.390"))
        self.assertEqual(28, self.first_after("1.99").day)
        self.assertEqual(28, self.first_after("1.388").day, "the installed one may be deleted by now")

    def test_the_manifest_of_one_version_is_fetched_by_its_tag(self):
        text = json.dumps({"packageName": release.PACKAGE, "versionCode": 383, "versionName": "1.390", "sha256": "cd" * 32})
        with mock.patch.object(release, "_gh", return_value=text) as gh:
            got = release.Published("o/r").manifest("1.390")
        self.assertEqual((383, "cd" * 32), (got.version_code, got.sha256))
        self.assertIn("hearthpane-v1.390", gh.call_args.args[0])

    def test_only_release_not_found_means_deleted(self):
        for stderr, deleted in (("release not found\n", True), ("no assets match the file pattern\n", False),
                                ("HTTP 502: Bad Gateway\n", False), ("", False)):
            with self.subTest(stderr):
                done = SimpleNamespace(returncode=1, stdout="", stderr=stderr)
                with mock.patch.object(release.subprocess, "run", return_value=done):
                    with self.assertRaises(release.ReleaseError) as raised:
                        release.Published("o/r").manifest("1.390")
                self.assertEqual(deleted, isinstance(raised.exception, release.ReleaseMissing))

    def test_none_when_nothing_is_newer_or_the_version_is_unreadable(self):
        for name in ("1.391", "None", ""):
            self.assertIsNone(self.first_after(name))


if __name__ == "__main__":
    unittest.main()
