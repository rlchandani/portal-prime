"""The isolated "back to Home" scenarios must count the frames Home draws when it reappears."""

import unittest

from perflib import scenarios


class ReturnScenariosTest(unittest.TestCase):
    def test_returns_count_frames_of_a_window_that_just_reappeared(self):
        for name in ("cc_return", "settings2home"):
            for step in scenarios.BASE[name]["steps"]:
                with self.subTest(scenario=name, step=step["name"]):
                    self.assertEqual((0, 1), tuple(step.get("flags", (0,))))

    def test_settings_return_keeps_each_frame_time(self):
        for step in scenarios.BASE["settings2home"]["steps"]:
            self.assertTrue(step.get("frame_ms"), step["name"])


if __name__ == "__main__":
    unittest.main()
