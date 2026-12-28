"""A Portal that waits some days before a new release is behind on purpose."""

import os
import sys
import unittest
from types import SimpleNamespace

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from smokelib.checks import fleet_api, version  # noqa: E402
from smokelib.model import FAIL, PASS, SKIP  # noqa: E402

PORTAL = SimpleNamespace(name="A")
NEW, OLD = 384, 383


def state(**changes):
    ota = {"installed": {"versionCode": OLD, "versionName": "1.390"}, "status": "available", "error": None,
           "retry": None, "devMode": False, "waitingFor": "release_wait",
           "wait": {"days": 3, "next": {"versionCode": NEW, "versionName": "1.391"}, "leftMs": 7_200_000}}
    return {**ota, **changes}


def context(ota, installed=OLD):
    reply = SimpleNamespace(ok=True, text="", body={"ok": True, "ota": ota})
    facts = SimpleNamespace(info={"app": {"versionCode": installed, "versionName": "x"}}, apk_path="/a/base.apk", adb=False)
    return SimpleNamespace(
        release=SimpleNamespace(version_code=NEW, version_name="1.391", sha256="ab" * 32),
        facts=lambda device: facts,
        fleet=SimpleNamespace(raw=lambda device, method, path: reply, sha256_of=lambda device, path: ("cd" * 32, 1)))


def ota_status(ota):
    return next(r for r in fleet_api.ota_status(context(ota), PORTAL) if r.check == "ota.status")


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
                self.assertEqual(FAIL, version.apk_sha(context(state(**other)), PORTAL)[0].status)

    def test_an_up_to_date_portal_passes_as_before(self):
        now = state(installed={"versionCode": NEW}, status="up_to_date", waitingFor=None, wait=None)
        self.assertEqual("up_to_date, retry null, error null", ota_status(now).detail)
        self.assertEqual(PASS, ota_status(now).status)

    def test_the_older_version_is_accepted_only_while_waiting(self):
        got = version.installed_version(context(state()), PORTAL)[0]
        self.assertEqual(PASS, got.status)
        self.assertIn("waiting", got.detail)
        self.assertEqual(SKIP, version.apk_sha(context(state()), PORTAL)[0].status)

    def test_a_version_newer_than_the_release_is_never_a_wait(self):
        got = version.installed_version(context(state(), installed=NEW + 1), PORTAL)[0]
        self.assertEqual(FAIL, got.status)


if __name__ == "__main__":
    unittest.main()
