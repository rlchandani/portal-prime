# Copyright (c) 2026 Starbright Lab.
# Licensed under the MIT license in the repository root.
"""Negative CLI contracts; build and SDK processes use the shared fixture."""
import json
import os
import shlex
import signal
import time
import unittest

from test_portal_release_readiness import PASSING_JVM_REPORT, ReadinessFixture


class ReleaseReadinessEdgesTest(unittest.TestCase):
    def setUp(self):
        self.fixture = ReadinessFixture()
        self.addCleanup(self.fixture.close)

    def assert_failed(self, fixture, result, error_pattern):
        self.assertNotEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertTrue((fixture.output / "receipt.json").is_file(), result.stderr)
        receipt = fixture.receipt()
        self.assertEqual("failed", receipt["status"])
        self.assertFalse(receipt["published"])
        self.assertFalse(receipt["deployed"])
        self.assertRegex(receipt["error"].lower(), error_pattern)
        self.assertFalse((fixture.output / "candidate.apk").exists())
        return receipt

    @staticmethod
    def gradle_body(fixture):
        return (fixture.repo / "gradlew").read_text().split("\n", 1)[1]

    def set_jvm_report(self, fixture, report):
        original = PASSING_JVM_REPORT
        body = self.gradle_body(fixture)
        self.assertIn(original, body)
        fixture.executable(fixture.repo / "gradlew", body.replace(original, report))

    def test_failed_gradle_has_actionable_receipt_without_inline_process_logs(self):
        f = self.fixture
        f.write("fail-gradle", "")
        marker = "fixture-process-output-do-not-inline"
        f.executable(f.repo / "gradlew",
                     f"import sys\nprint({marker!r})\nprint({marker!r}, file=sys.stderr)\n"
                     + self.gradle_body(f))
        result = f.run()
        receipt = self.assert_failed(f, result, r"gradle|build|gate")
        self.assertNotIn(marker, result.stdout + result.stderr)
        self.assertNotIn(marker, json.dumps(receipt))
        self.assertTrue(any(marker in path.read_text(errors="replace")
                            for path in f.output.rglob("*.log")),
                        "Process output must remain available in a gate log")

    def test_missing_jvm_reports_cannot_report_ready(self):
        f = self.fixture
        f.write("missing-tests", "")
        self.assert_failed(f, f.run(), r"jvm|report|test")

    def test_zero_test_or_empty_jvm_reports_cannot_report_ready(self):
        for report in ('<testsuite tests="0" failures="0" errors="0" skipped="0"/>', ""):
            with self.subTest(report=report):
                f = ReadinessFixture()
                self.addCleanup(f.close)
                self.set_jvm_report(f, report)
                self.assert_failed(f, f.run(), r"jvm|report|test|zero")

    def test_failed_or_errored_jvm_report_overrides_successful_gradle_exit(self):
        for failures, errors in ((1, 0), (0, 1)):
            with self.subTest(failures=failures, errors=errors):
                f = ReadinessFixture()
                self.addCleanup(f.close)
                self.set_jvm_report(
                    f, f'<testsuite tests="3" failures="{failures}" errors="{errors}" skipped="0"/>')
                self.assert_failed(f, f.run(), r"jvm|report|test|fail|error")

    def test_unsigned_baseline_is_rejected(self):
        f = self.fixture
        f.baseline.write_text(json.dumps(dict(f.metadata, code=61, signer="")))
        self.assert_failed(f, f.run(), r"sign|verify|certificate")

    def test_unsigned_candidate_is_rejected(self):
        f = self.fixture
        f.write("candidate.json", json.dumps(dict(f.metadata, signer="")))
        self.assert_failed(f, f.run(), r"sign|verify|certificate")

    def test_wrong_candidate_package_is_rejected(self):
        f = self.fixture
        f.write("candidate.json", json.dumps(dict(f.metadata, package="com.example.other")))
        self.assert_failed(f, f.run(), r"package")

    def test_missing_baseline_is_a_failure_without_signer_fallback(self):
        f = self.fixture
        f.baseline.unlink()
        self.assert_failed(f, f.run(), r"baseline|apk")

    def test_existing_output_receipt_and_candidate_are_preserved(self):
        f = self.fixture
        f.output.mkdir()
        sentinels = {"receipt.json": b"accepted receipt sentinel\n",
                     "candidate.apk": b"accepted candidate sentinel\n"}
        for name, contents in sentinels.items():
            (f.output / name).write_bytes(contents)
        result = f.run()
        self.assertNotEqual(0, result.returncode)
        self.assertRegex((result.stdout + result.stderr).lower(), r"output|exist")
        self.assertEqual(set(sentinels), {p.name for p in f.output.iterdir()})
        for name, contents in sentinels.items():
            self.assertEqual(contents, (f.output / name).read_bytes())

    @unittest.skipUnless(os.name == "posix", "Process-group timeout contract is POSIX")
    def test_timeout_stops_a_started_gradle_child_with_its_whole_group(self):
        # The limit covers the whole CLI run, and on a busy machine the checks before
        # Gradle can use up a short one. Only then is a longer one tried; as soon as a
        # child has started, that run has to pass.
        for limit in (2, 10, 60):
            f = ReadinessFixture()
            self.addCleanup(f.close)
            group, child = self.gradle_that_outlives_every_limit(f)
            # The real CLI. Gradle and its child would go on for ten minutes, so a CLI
            # that waits for either of them runs into this bound and fails the test.
            result = f.run("--timeout-seconds", str(limit), wait=limit + 60)
            receipt = self.assert_failed(f, result, r"timed out|deadline expired")
            if self.recorded_pid(child) is None:
                continue
            self.assertRegex(receipt["error"], r"^android-gates timed out")
            self.assertTrue(self.group_is_gone(self.recorded_pid(group)),
                            "A process of the timed-out Gradle group survived")
            return
        self.fail("The child never started: " + json.dumps(receipt))

    def gradle_that_outlives_every_limit(self, f):
        """A gradlew with a child of its own; returns the files that will hold their pids."""
        group, child = f.root / "gradle-pid", f.root / "child-pid"
        body = f"echo $$ > {shlex.quote(str(child))}; sleep 600; :"
        gradle = f.repo / "gradlew"
        gradle.write_text("#!/bin/sh\n"
                          f"echo $$ > {shlex.quote(str(group))}\n"
                          f"/bin/sh -c {shlex.quote(body)} >/dev/null 2>&1 &\n"
                          "sleep 600\n")
        gradle.chmod(0o755)

        def cleanup_group():
            pid = self.recorded_pid(group)
            if pid is not None:
                try:
                    os.killpg(pid, signal.SIGKILL)
                except (ProcessLookupError, PermissionError):
                    pass

        self.addCleanup(cleanup_group)
        return group, child

    @staticmethod
    def recorded_pid(path):
        """None before the process has started and written its whole line."""
        text = path.read_text() if path.exists() else ""
        return int(text) if text.endswith("\n") else None

    @staticmethod
    def group_is_gone(pid):
        """The CLI has sent its signals by now; the system may still be clearing up."""
        end = time.monotonic() + 30
        while time.monotonic() < end:
            try:
                os.killpg(pid, 0)
            except ProcessLookupError:
                return True
            except PermissionError:
                pass  # macOS, while only finished processes are left
            time.sleep(0.05)
        return False

    def test_source_changed_by_gradle_invalidates_the_receipt(self):
        f = self.fixture
        source = f.write("app/src/main/source.kt", "// original source\n")
        f.git("add", "app/src/main/source.kt")
        body = self.gradle_body(f).replace(
            "r=pathlib.Path.cwd()",
            "r=pathlib.Path.cwd()\n"
            "(r/'app/src/main/source.kt').write_text('// changed during checks\\n')",
        )
        f.executable(f.repo / "gradlew", body)
        result = f.run()
        self.assert_failed(f, result, r"source|input|chang")
        self.assertEqual("// changed during checks\n", source.read_text())

    def test_missing_sdk_or_failed_sdk_tool_cannot_report_ready(self):
        for scenario in ("missing-sdk", "aapt", "apksigner"):
            with self.subTest(scenario=scenario):
                f = ReadinessFixture()
                self.addCleanup(f.close)
                if scenario == "missing-sdk":
                    extra = ("--sdk", str(f.root / "absent-sdk"))
                else:
                    f.executable(f.sdk / "build-tools/36.0.0" / scenario, "raise SystemExit(9)\n")
                    extra = ()
                self.assert_failed(f, f.run(*extra),
                                   r"sdk|aapt|apksigner|sign|metadata|build.tools")


if __name__ == "__main__":
    unittest.main()
