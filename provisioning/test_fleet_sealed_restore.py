#!/usr/bin/env python3
# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""Offline restore checks for sealed snapshots, against a loopback stand-in Portal."""

import base64
import json
import os
from pathlib import Path
import shutil
import stat
import subprocess
import sys
import tempfile
import time
import unittest


SOURCE = Path(__file__).resolve().parent
sys.path.insert(0, str(SOURCE))
from sealed_portal_fake import FAKE_ADB, FakeSealedPortal, SECRET_MARKERS  # noqa: E402

SERIAL = "public-sealed-room"
OTHER = "public-other-room"
TOKEN = "synthetic-sealed-restore-token"
FAKE_CLI = r'''#!/usr/bin/env python3
import json, os, sys
with open(os.environ["FAKE_CALLS"], "a") as stream:
    stream.write(json.dumps(sys.argv[1:]) + "\n")
sys.exit(95)
'''

APPS_CLI = r'''#!/usr/bin/env python3
import json, sys
if sys.argv[1] == "install":
    print(json.dumps({"ok": True, "packageName": sys.argv[2], "result": "installed"}))
else:
    print(json.dumps({"ok": True, "apps": [{"packageName": "org.alpha", "installed": True}]}))
'''


class SealedRestoreTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(prefix="public-sealed-restore-")
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.kit = self.root / "kit"
        self.kit.mkdir()
        for name in ("fleet-restore.sh", "fleet-backup-data.py", "fleet-backup-seal.py"):
            shutil.copyfile(SOURCE / name, self.kit / name)
        self.cli = self.root / "fleetctl"
        self.cli.write_text(FAKE_CLI)
        self.cli.chmod(0o700)
        self.calls = self.root / "calls.jsonl"
        self.adb = self.root / "adb"
        self.adb.write_text(FAKE_ADB)
        self.adb.chmod(0o700)
        self.tmp = self.root / "tmp"
        self.tmp.mkdir()
        self.key_file = self.root / "mac" / "fleet-backup-key"
        self.registry = self.kit / "fleet"
        self.registry.mkdir(mode=0o700)
        self.portals = {SERIAL: self.portal(SERIAL, "Sealed Room"), OTHER: self.portal(OTHER, "Other Room")}
        self.portals[OTHER].device = "fedcba9876543210fedcba9876543210"
        self.backup = self.snapshot(SERIAL)

    def portal(self, serial, name):
        portal = FakeSealedPortal(TOKEN)
        self.addCleanup(portal.close)
        path = self.registry / (serial + ".json")
        path.write_text(json.dumps({"serial": serial, "name": name, "ip": "127.0.0.1",
                                    "agentPort": portal.port, "token": TOKEN}))
        path.chmod(0o600)
        return portal

    def env(self):
        return {**os.environ, "PYTHONDONTWRITEBYTECODE": "1", "FLEETCTL": str(self.cli),
                "IMMORTAL_FLEET_DIR": str(self.registry), "FAKE_CALLS": str(self.calls),
                "IMMORTAL_BACKUP_KEYSTORE": "file", "IMMORTAL_BACKUP_KEY_FILE": str(self.key_file),
                "TMPDIR": str(self.tmp), "IMMORTAL_BACKUP_ADB": str(self.adb),
                "FAKE_ADB_CALLS": str(self.root / "adb-calls.jsonl"),
                "FAKE_ADB_PORTS": json.dumps({s: p.port for s, p in getattr(self, "portals", {}).items()})}

    def snapshot(self, serial, name="snap"):
        directory = self.kit / "backups" / serial / name
        directory.mkdir(parents=True)
        (directory / "registry.json").write_text(json.dumps({"serial": serial, "token": "old"}))
        result = subprocess.run([sys.executable, str(self.kit / "fleet-backup-seal.py"), "export",
                                 str(self.registry / (serial + ".json")), str(directory)],
                                env=self.env(), capture_output=True, text=True, timeout=60)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.exported = result.stdout + result.stderr
        latest = directory.parent / "latest"
        latest.unlink(missing_ok=True)
        latest.symlink_to(name)
        self.portals[serial].calls.clear()
        return directory

    def restore(self, target, *args, answer=""):
        result = subprocess.run(["/bin/bash", str(self.kit / "fleet-restore.sh"), target, *args],
                                env=self.env(), capture_output=True, text=True, timeout=60, cwd=self.kit,
                                input=answer)
        output = result.stdout + result.stderr
        self.assertNotIn(TOKEN, output)
        for marker in SECRET_MARKERS:
            self.assertNotIn(marker, output)
        self.assertFalse(self.calls.exists(), "a preferences restore needs no other device command")
        self.assertEqual(list(self.tmp.rglob("*")), [], "restore must leave no scratch files")
        return result.returncode, output

    def change_portal(self, serial=SERIAL):
        portal = self.portals[serial]
        portal.prefs = {"immortal_screensaver": {"dark_room_lux": ["i", 12]}}
        portal.files = {}
        return portal

    def test_same_device_round_trip_restores_preferences(self):
        portal = self.change_portal()
        code, output = self.restore(SERIAL, "--prefs")
        self.assertEqual(code, 0, output)
        self.assertEqual(portal.prefs["immortal_screensaver"]["dark_room_lux"], ["i", 7])
        self.assertEqual(portal.prefs["immortal_household"]["k"], ["s", SECRET_MARKERS[0]])
        self.assertIn("files/household_list.json", portal.files)
        self.assertEqual(portal.applied_household, [])
        self.assertIn("restored 4 preference files", output)
        self.assertIn("reboot the Portal", output)
        self.assertEqual(portal.calls, [("/backup/import", "begin"), ("/backup/import", "apply")])

    def test_entries_other_portals_may_change_again_are_told(self):
        portal = self.portals[SERIAL]
        portal.created_at = int(time.time() * 1000)
        self.snapshot(SERIAL, "fresh")
        code, output = self.restore(SERIAL, "--prefs")
        self.assertEqual(code, 0, output)
        self.assertNotIn("since the backup", output)
        self.assertNotIn("days old", output)
        portal.newer_elsewhere = 4
        time.sleep(2)  # the routes' minimum gap
        code, output = self.restore(SERIAL, "--prefs")
        self.assertEqual(code, 0, output)
        self.assertIn("4 entries were added, changed or deleted since the backup; other Portals may change or delete them again", output)

    def test_deleted_entries_come_back_only_after_a_yes(self):
        portal = self.change_portal()
        portal.deleted_here = {"chores": 0, "list": 2, "reminders": 1}
        for answer in ("", "\n", "no\n", "yes please\n"):
            code, output = self.restore(SERIAL, "--prefs", "--bring-back-deleted", answer=answer)
            self.assertEqual(code, 3, output)
            self.assertIn("Deleted on this Portal since the backup: 2 list items, 1 reminder.", output)
            self.assertIn("on purpose", output)
            self.assertIn("no settings or entries were restored", output)
            self.assertNotIn("stay installed", output)
            self.assertNotIn("unconfirmed", output)
        self.assertEqual(portal.applied, [(True, True)] * 4, "only counted")
        self.assertEqual(portal.files, {})
        portal.applied.clear()
        code, output = self.restore(SERIAL, "--prefs", "--bring-back-deleted", answer="yes\n")
        self.assertEqual(code, 0, output)
        self.assertEqual(portal.applied, [(True, True), (False, True)])
        self.assertIn("brought back on every Portal: 2 list items, 1 reminder", output)
        self.assertIn("files/household_list.json", portal.files)

    def test_after_a_no_the_apps_installed_in_the_same_run_are_told(self):
        portal = self.change_portal()
        portal.deleted_here = {"chores": 1, "list": 0, "reminders": 0}
        (self.backup / "apps.json").write_text(json.dumps(
            {"ok": True, "apps": [{"packageName": "org.alpha", "installed": True}]}))
        self.cli.write_text(APPS_CLI)
        result = subprocess.run(["/bin/bash", str(self.kit / "fleet-restore.sh"), SERIAL, "--apps", "--prefs",
                                 "--bring-back-deleted"], env=self.env(), capture_output=True, text=True, timeout=60,
                                cwd=self.kit, input="no\n")
        self.assertEqual(result.returncode, 3, result.stdout + result.stderr)
        self.assertIn("confirmed present: org.alpha", result.stdout)
        self.assertIn("no settings or entries were restored", result.stdout)
        self.assertIn("the apps installed before in this run stay installed", result.stdout)
        self.assertNotIn("nothing was restored", result.stdout + result.stderr)
        self.assertEqual(portal.files, {})

    def test_without_the_flag_nobody_is_asked_and_nothing_is_sent(self):
        portal = self.change_portal()
        portal.deleted_here = {"chores": 1, "list": 0, "reminders": 0}
        code, output = self.restore(SERIAL, "--prefs")
        self.assertEqual(code, 0, output)
        self.assertEqual(portal.applied, [(False, False)])
        self.assertNotIn("Bring", output)

    def test_with_nothing_deleted_nobody_is_asked(self):
        portal = self.change_portal()
        code, output = self.restore(SERIAL, "--prefs", "--bring-back-deleted")
        self.assertEqual(code, 0, output)
        self.assertIn("nothing in this backup was deleted on this Portal since", output)
        self.assertEqual(portal.applied, [(True, True), (False, True)], "what an earlier run brought back must stay")

    def test_chores_that_cannot_come_back_are_told_before_the_question(self):
        portal = self.change_portal()
        portal.left_deleted = 1
        code, output = self.restore(SERIAL, "--prefs", "--bring-back-deleted")
        self.assertEqual(code, 0, output)
        self.assertIn("1 deleted chore can't be brought back: moved to a child this backup doesn't have", output)
        self.assertNotIn("nothing in this backup was deleted", output)
        portal.left_deleted, portal.deleted_here = 2, {"chores": 1, "list": 0, "reminders": 0}
        time.sleep(2)
        code, output = self.restore(SERIAL, "--prefs", "--bring-back-deleted", answer="no\n")
        self.assertEqual(code, 3, output)
        self.assertLess(output.index("2 deleted chores can't"), output.index("Bring them back?"))

    def test_a_portal_too_old_to_bring_back_restores_nothing(self):
        portal = self.change_portal()
        portal.deleted_here = None
        code, output = self.restore(SERIAL, "--prefs", "--bring-back-deleted", answer="yes\n")
        self.assertEqual(code, 1, output)
        self.assertIn("update Hearthpane first", output)
        self.assertEqual(portal.applied, [(True, True)])
        time.sleep(2)
        check = subprocess.run([sys.executable, str(self.kit / "fleet-backup-seal.py"), "import",
                                str(self.registry / (SERIAL + ".json")), str(self.backup), "--dry-run",
                                "--bring-back-deleted"],
                               env=self.env(), capture_output=True, text=True, timeout=60)
        self.assertEqual(check.returncode, 1, check.stderr)
        self.assertIn("update Hearthpane first", check.stderr)

    def test_a_connection_dropped_while_counting_has_changed_nothing(self):
        portal = self.change_portal()
        portal.drop_apply = True
        code, output = self.restore(SERIAL, "--prefs", "--bring-back-deleted", answer="yes\n")
        self.assertNotEqual(code, 0)
        self.assertIn("dropped during the check; nothing was changed", output)
        self.assertEqual(portal.applied, [(True, True)])

    def test_bringing_back_needs_this_portals_own_sealed_backup(self):
        for args in (("--prefs", "--cross-device"), ("--apps",)):
            code, output = self.restore(SERIAL, "--bring-back-deleted", *args)
            self.assertEqual(code, 2, output)
            self.assertIn("--bring-back-deleted needs --prefs", output)
        self.assertEqual(self.portals[SERIAL].calls, [])

    def test_an_old_backup_says_that_deleted_entries_come_back_everywhere(self):
        portal = self.portals[SERIAL]
        portal.files["files/household_reminders.json"] = base64.b64encode(b"{}").decode()
        for days, told in ((40, "(household list: 30 days)"), (50, "(household list: 30 days, reminders: 45 days)")):
            portal.created_at = int(time.time() * 1000) - days * 24 * 60 * 60 * 1000 - 60_000
            time.sleep(2)
            self.snapshot(SERIAL, "old-%d" % days)
            code, output = self.restore(SERIAL, "--prefs")
            self.assertEqual(code, 0, output)
            self.assertIn("this backup is %d days old" % days, output)
            self.assertIn(told, output)
            self.assertIn("comes back on every Portal", output)

    def test_a_dropped_connection_asks_to_run_it_again(self):
        portal = self.change_portal()
        portal.drop_apply = True
        code, output = self.restore(SERIAL, "--prefs")
        self.assertNotEqual(code, 0)
        self.assertIn("may or may not have finished; run it again", output)
        self.assertNotIn("could not reach", output)
        time.sleep(2)
        check = subprocess.run([sys.executable, str(self.kit / "fleet-backup-seal.py"), "import",
                                str(self.registry / (SERIAL + ".json")), str(self.backup), "--dry-run"],
                               env=self.env(), capture_output=True, text=True, timeout=60)
        self.assertNotEqual(check.returncode, 0)
        self.assertIn("dropped during the check; nothing was changed", check.stderr)
        self.assertNotIn("run it again", check.stderr)
        portal.drop_apply = False
        time.sleep(2)
        code, output = self.restore(SERIAL, "--prefs")
        self.assertEqual(code, 0, output)

    def test_a_restore_that_could_not_be_undone_asks_to_run_it_again(self):
        portal = self.change_portal()
        portal.apply = lambda body: (500, {"ok": False, "error": "restore_incomplete"})
        code, output = self.restore(SERIAL, "--prefs")
        self.assertNotEqual(code, 0)
        self.assertIn("could not be undone completely", output)
        self.assertIn("run it again", output)

    def test_a_list_left_out_of_the_backup_is_named(self):
        self.assertNotIn("can't be read", self.exported)
        self.portals[SERIAL].unreadable = ["files/household_list.json", "files/unknown\nname"]
        time.sleep(2)
        self.snapshot(SERIAL, "partial")
        self.assertIn("warning: the household list on this Portal can't be read, so this backup has none", self.exported)
        self.assertNotIn("unknown", self.exported)

    def test_a_rate_limited_step_is_retried_after_its_wait(self):
        portal = self.change_portal()
        # Deterministic: the first begin is refused however long the restore script takes to start
        # (a wall-clock gap flaked under load in ci-local, 2026-11-22).
        portal.force_rate_limit[("/backup/import", "POST", "begin")] = 1
        code, output = self.restore(SERIAL, "--prefs")
        self.assertEqual(code, 0, output)
        self.assertEqual(portal.rate_limited, 1)
        self.assertEqual(portal.prefs["immortal_screensaver"]["dark_room_lux"], ["i", 7])

    def test_the_wire_never_carries_the_archive_key_or_plaintext(self):
        portal = self.change_portal()
        seen = []
        original = portal.apply
        portal.apply = lambda body: (seen.append(json.dumps(body)), original(body))[1]
        code, output = self.restore(SERIAL, "--prefs")
        self.assertEqual(code, 0, output)
        sealed = json.loads((self.backup / "sealed-backup.json").read_text())["backup"]
        self.assertNotIn(sealed["wrappedKey"], seen[0], "the data key must be re-wrapped to the one-time key")
        for marker in SECRET_MARKERS:
            self.assertNotIn(marker, seen[0])

    def test_dry_run_opens_locally_and_never_contacts_the_portal(self):
        portal = self.change_portal()
        code, output = self.restore(SERIAL, "--prefs", "--dry-run")
        self.assertEqual(code, 0, output)
        self.assertIn("sealed backup of %s" % SERIAL, output)
        self.assertIn("4 preference files (5 values)", output)
        self.assertEqual(portal.calls, [])
        self.assertEqual(portal.prefs["immortal_screensaver"]["dark_room_lux"], ["i", 12])

    def test_another_portal_needs_cross_device_and_gets_household_only(self):
        other = self.portals[OTHER]
        code, output = self.restore(OTHER, "--prefs", "--backup", str(self.backup))
        self.assertNotEqual(code, 0)
        self.assertIn("needs --cross-device", output)
        self.assertEqual(other.calls, [], "refused before the Portal is contacted")
        before = json.dumps(other.prefs, sort_keys=True)
        code, output = self.restore(OTHER, "--prefs", "--cross-device", "--backup", str(self.backup))
        self.assertEqual(code, 0, output)
        self.assertEqual(json.dumps(other.prefs, sort_keys=True), before)
        self.assertEqual(other.applied_household, [{"screensaver.shuffle": True}])
        self.assertIn("device-local and secret items skipped", output)
        self.assertEqual(output.strip().splitlines()[-4:], [
            "  reboot the Portal to finish (some screens read their settings at start)",
            "  if this Portal shares a household with others: settings the household ever changed go back to its values",
            "  within moments, and the rest stay different on this Portal alone. The restore sends none to the others.",
            "done."])

    def test_only_a_cross_device_restore_says_that_settings_may_not_last(self):
        self.change_portal()
        code, output = self.restore(SERIAL, "--prefs")
        self.assertEqual(code, 0, output)
        self.assertNotIn("go back to its values", output)
        check = subprocess.run([sys.executable, str(self.kit / "fleet-backup-seal.py"), "import",
                                str(self.registry / (OTHER + ".json")), str(self.backup), "--cross-device", "--dry-run"],
                               env=self.env(), capture_output=True, text=True, timeout=60)
        self.assertEqual(check.returncode, 0, check.stderr)
        self.assertIn("go back to its values", check.stdout)

    def test_portal_side_device_check_is_reported(self):
        portal = self.change_portal()
        portal.device = "fedcba9876543210fedcba9876543210"  # e.g. reinstalled with another signing key
        code, output = self.restore(SERIAL, "--prefs")
        self.assertNotEqual(code, 0)
        self.assertIn("app identity differs", output)
        self.assertEqual(portal.prefs["immortal_screensaver"]["dark_room_lux"], ["i", 12])

    def test_same_serial_restores_after_an_identity_change_on_this_serial_only(self):
        portal = self.change_portal()
        portal.device = "fedcba9876543210fedcba9876543210"
        code, output = self.restore(SERIAL, "--prefs")
        self.assertIn("--same-serial", output)
        code, output = self.restore(SERIAL, "--prefs", "--same-serial")
        self.assertEqual(code, 0, output)
        self.assertEqual(portal.prefs["immortal_household"]["k"], ["s", SECRET_MARKERS[0]])
        other = self.portals[OTHER]
        code, output = self.restore(OTHER, "--prefs", "--same-serial", "--backup", str(self.backup))
        self.assertNotEqual(code, 0)
        self.assertEqual(other.calls, [], "the serial check runs before the Portal is contacted")

    def test_a_changed_snapshot_fails_before_any_device_call(self):
        path = self.backup / "sealed-backup.json"
        snapshot = json.loads(path.read_text())
        ciphertext = bytearray(base64.b64decode(snapshot["backup"]["ciphertext"]))
        ciphertext[9] ^= 1
        snapshot["backup"]["ciphertext"] = base64.b64encode(bytes(ciphertext)).decode()
        path.write_text(json.dumps(snapshot))
        code, output = self.restore(SERIAL, "--prefs")
        self.assertNotEqual(code, 0)
        self.assertIn("seal does not verify", output)
        self.assertEqual(self.portals[SERIAL].calls, [])

    def test_a_missing_backup_key_fails_before_any_device_call(self):
        self.key_file.unlink()
        code, output = self.restore(SERIAL, "--prefs")
        self.assertNotEqual(code, 0)
        self.assertIn("no fleet backup key", output)
        self.assertEqual(self.portals[SERIAL].calls, [])

    def test_a_symlinked_sealed_file_is_refused(self):
        path = self.backup / "sealed-backup.json"
        moved = self.root / "elsewhere.json"
        path.rename(moved)
        path.symlink_to(moved)
        code, output = self.restore(SERIAL, "--prefs")
        self.assertNotEqual(code, 0)
        self.assertEqual(self.portals[SERIAL].calls, [])

    def test_cross_device_and_config_need_the_right_snapshot(self):
        code, output = self.restore(SERIAL, "--config")
        self.assertEqual(code, 2)
        self.assertIn("restores with --prefs", output)
        legacy = self.kit / "backups" / SERIAL / "legacy"
        (legacy / "shared_prefs").mkdir(parents=True)
        (legacy / "shared_prefs" / "a.xml").write_text("<map/>")
        code, output = self.restore(SERIAL, "--prefs", "--cross-device", "--backup", str(legacy))
        self.assertEqual(code, 2)
        self.assertIn("need --prefs and a sealed snapshot", output)
        code, output = self.restore(SERIAL, "--prefs", "--cross-device", "--same-serial")
        self.assertEqual(code, 2)

    def test_the_snapshot_file_is_private_and_sealed(self):
        path = self.backup / "sealed-backup.json"
        self.assertEqual(stat.S_IMODE(path.stat().st_mode), 0o600)
        data = path.read_bytes()
        for marker in SECRET_MARKERS:
            self.assertNotIn(marker.encode(), data)
        self.assertNotIn(TOKEN.encode(), data)


if __name__ == "__main__":
    unittest.main()
