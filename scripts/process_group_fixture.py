# Copyright (c) 2026 Starbright Lab.
# Licensed under the MIT license in the repository root.
"""A process with a child, for tests that a time limit stops a whole process group."""
import os
import shlex
import signal
import time


class LastingGroup:
    """Both processes would go on for [seconds]; the leader's file and the child's begin with their pids.

    A limit can be over before the child runs, on a busy machine. Such a run proves nothing:
    repeat it with a longer limit while [child_started] is false.
    """

    def __init__(self, directory, seconds):
        self.leader, self.child = directory / "leader-pid", directory / "child-pid"
        # Neither sleep holds the caller's output pipe: a caller that reads it to the end would
        # otherwise wait for a survivor to finish by itself, and nothing would be left to find.
        body = f"echo $$ > {shlex.quote(str(self.child))}; sleep {seconds}; :"
        self.script = (f"echo $$ $(ps -o pgid= -p $$) > {shlex.quote(str(self.leader))}\n"
                       f"/bin/sh -c {shlex.quote(body)} >/dev/null 2>&1 &\n"
                       f"sleep {seconds} >/dev/null 2>&1\n:\n")

    @staticmethod
    def numbers(path):
        """Empty before the process has started and written its whole line."""
        text = path.read_text() if path.exists() else ""
        return [int(word) for word in text.split()] if text.endswith("\n") else []

    @classmethod
    def pid(cls, path):
        return next(iter(cls.numbers(path)), None)

    @property
    def child_started(self):
        return self.pid(self.child) is not None

    def is_gone(self):
        """No process of the group is left. Stopped ones may still be cleared up by the system."""
        leader, group = self.numbers(self.leader)
        if group != leader:
            # There never was a group with the leader's number, so its absence would prove nothing.
            raise AssertionError(f"The process {leader} was not started as the leader of its own group")
        end = time.monotonic() + 30
        while time.monotonic() < end:
            try:
                os.killpg(leader, 0)
            except ProcessLookupError:
                return True
            except PermissionError:
                pass  # macOS, while only finished processes are left
            time.sleep(0.05)
        return False

    def stop(self):
        """For cleanup, when the tested code left something running."""
        pid = self.pid(self.leader)
        if pid is not None:
            try:
                os.killpg(pid, signal.SIGKILL)
            except (ProcessLookupError, PermissionError):
                pass
