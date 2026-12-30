"""personal-home: the test person's Home comes in and leaves; nothing real is shown and nobody stays behind."""

import json
import os
import tempfile
import unittest
from unittest import mock

from perflib import notes, scenarios
from perflib.engine import Options
from perflib.proc import Proc
from perflib.session import run_session
from tests.fakes import OFFICIAL_SHA, SERIAL, FakeOfficial, FakePortal, OpenLock
from tests.test_uidump import dump, node


class PeoplePortal(FakePortal):
    """Answers whos_there_debug like the app: a view only while recognition is on and someone is enrolled."""

    def __init__(self, enabled=True, **kw):
        super().__init__(**kw)
        self.enabled = enabled
        self.person = None
        self.personal = False
        self.trail = []

    def _shell(self, cmd):
        self.trail.append(cmd)
        if cmd.startswith("uiautomator dump"):
            self.shells.append(cmd)
            return Proc(0, dump(node("[100,750][160,780]", t="Home"), node("[300,750][360,780]", t="Apps"),
                                node("[500,750][560,780]", t="Tools")))
        return super()._shell(cmd)

    def _fleet(self, args):
        reply = super()._fleet(args)
        if args[:3] != ["raw", "POST", "/action"] or json.loads(args[3])["action"] != "whos_there_debug":
            return reply
        body = json.loads(args[3])
        self.trail.append(body)
        if body.get("seedTestPerson"):
            self.person = body.get("testRole", "ADULT")
        if body.get("clearTestPerson"):
            self.person, self.personal = None, False
        if "simulate" in body:
            self.personal = self.enabled and self.person is not None and body["simulate"] != "shared"
        return Proc(0, json.dumps({"ok": True, "result": {"status": {"personalHome": self.personal}}}))


class PersonalHomeTest(unittest.TestCase):
    def setUp(self):
        self.out = tempfile.mkdtemp()
        patcher = mock.patch.object(notes, "notes_file", lambda serial: os.path.join(self.out, "notes.txt"))
        patcher.start()
        self.addCleanup(patcher.stop)

    def _run(self, portal):
        official = FakeOfficial()
        return run_session(serial=SERIAL, scenario_name="personal-home", builds=[official.latest()],
                           options=Options(reps=2, settle_s=0), out_dir=self.out, lock=OpenLock(),
                           fleetctl="/x/fleetctl", official=official, runner=portal, log=lambda m: None)[0]

    def test_measures_ten_arrivals_and_removes_the_test_person(self):
        portal = PeoplePortal(sha=OFFICIAL_SHA)
        result = self._run(portal)
        self.assertEqual(result["status"], "ok", result.get("error"))
        self.assertEqual([s["step"] for s in result["samples"]], ["arrive", "leave"] * 10)
        self.assertIsNone(portal.person)
        self.assertTrue(result["restore"]["ok"], result["restore"])

    def test_the_status_check_stays_out_of_the_measured_window(self):
        portal = PeoplePortal(sha=OFFICIAL_SHA)
        self._run(portal)
        inside, asked = False, 0
        for entry in portal.trail:
            if isinstance(entry, str) and entry.endswith("reset >/dev/null"):
                inside = True
            elif isinstance(entry, str) and "framestats" in entry:
                inside = False
            elif entry == {"action": "whos_there_debug"}:
                asked += 1
                self.assertFalse(inside, "status read inside a measured window")
        self.assertEqual(asked, 20)

    def test_recognition_off_fails_instead_of_measuring_nothing(self):
        portal = PeoplePortal(enabled=False, sha=OFFICIAL_SHA)
        result = self._run(portal)
        self.assertEqual(result["status"], "error")
        self.assertIn("personal Home shown: False", result["error"])
        self.assertIsNone(portal.person, "restore removes the test person after a failed run too")
        self.assertIn("test person removed", [s["step"] for s in result["restore"]["steps"]])

    def test_no_screenshots_of_a_home(self):
        self.assertFalse(scenarios.get("personal-home")["screenshots"])


if __name__ == "__main__":
    unittest.main()
