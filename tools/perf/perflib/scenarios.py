"""The scenario registry: each benchmark as a small declarative entry.

An entry:
  summary        one line for `bench.py scenarios`
  screenshots    False = the screenshot helper refuses for this scenario, whatever the flags
  start          activity each rep starts from (we bring Home up; anything else aborts)
  session        actions once after every install (e.g. Mini emulation)
  setup          actions at the start of every rep (not measured)
  warmup         unmeasured passes of [steps] at the start of every rep
  inner          measured passes of [steps] per rep
  steps          measured steps; each: name, do (actions), optional pre (unmeasured lead-in actions,
                 e.g. a turn) + pre_wait (s from the lead-in to the window), frame_ms (keep each frame's
                 time in the sample), and either
                   wait (s) -> one framestats window, or
                   poll (s) -> framestats polled back to back, de-duplicated; with beats=True each
                               photo_beat (0.5 s before .. 3 s after) is one sample, the first skipped
                 flags: accepted framestats Flags (default (0,); CC steps (0, 1))
                 expect: the short activity name that must be resumed afterwards (else abort)
  teardown       actions at the end of every rep
  test_person    True = the scenario adds the operator test person; restore removes it, whatever happened
  audit          screens for the uiautomator overflow audit (replaces steps)
  ota            True = run by perflib/ota.py (builds: previous + latest official), not the step engine

Actions are (verb, arg) tuples, run by engine.ACTIONS: tap_label, tap_desc, fleet, key, swipe_left, swipe_right,
sleep, home, dream, test_source, orientation, mini, expect_personal, screenshot.
"""

CC_OPEN = {"action": "open_control_center", "screen": "map"}
DOOR_ROW = "door is open"
# Control Center steps count Flags 0 and 1, as the cc-* A/B scripts did: on BACK to Home every Home
# frame carries Flags 1 (window became visible), so flags-0-only reads an empty window.
# settings2home needs the same rule for the same reason.
CC_FLAGS = (0, 1)
HOME = "HomeActivity"
CC = "ControlCenterActivity"
SETTINGS = "ImmortalSettingsActivity"
MINI_SIZES = {"portrait": "800x1280", "landscape": "1280x800"}
PIN_INTERVAL_S = 15
HOUSEHOLD_WINDOW_S = 300
AUDIT_SCREENS = ("home", "apps", "tools", "control_center", "settings", "calls", "store")


def _tab(label, name):
    return {"name": name, "do": [("tap_label", label)], "wait": 2.5, "expect": HOME}


def _who(**body):
    return ("fleet", {"action": "whos_there_debug", **body})


# rotation-tab-after: a turn, then the next Home tab tapped TAB_AFTER_TURN_S after it; the window opens
# at the tap (the turn's own frames are not in it). Each delay gets both turns and three different tabs;
# a pass ends where it started (landscape, Home tab).
_TAB_AFTER_PLAN = (("portrait", 0.6, "Apps"), ("landscape", 3.0, "Tools"), ("portrait", 3.0, "Home"),
                   ("landscape", 0.6, "Apps"), ("portrait", 0.6, "Tools"), ("landscape", 3.0, "Home"))


def _tab_after_turn(turn, delay, label):
    return {"name": f"tab-{delay:g}s", "pre": [("orientation", turn)], "pre_wait": delay,
            "do": [("tap_label", label)], "wait": 2.5, "expect": HOME, "frame_ms": True}


# Every Tools-tab tool, opened from the library and closed through the Tools dock tab, one pass
# per inner rep (owner request 2026-12-03). No warmup: the first pass after an install measures each
# tool's first open of the process, the second its warm reopen. Below-the-fold tools are reached
# through their category tab; Speed test is hidden without Advanced settings and is not cycled.
TOOLS_ALL = [  # (tool, category tab or None, card title). Cards show a live summary, not a tagline.
    ("alarm", None, "Alarm"),
    ("timers", None, "Timers"),
    ("reminders", None, "Reminders"),
    ("countdowns", None, "Countdowns"),
    ("converter", None, "Converter"),
    ("lamp", None, "Lamp"),
    ("notes", None, "Leave a note"),
    ("camera", None, "Cameras"),
    ("intercom", None, "Intercom"),
    ("guests", None, "Guests"),
    ("stories", "Home & downtime", "Bedtime story"),
    ("iss", "Discover", "ISS passes"),
    ("aurora", "Discover", "Aurora outlook"),
]


def _tools_all():
    steps = []
    for tool, category, title in TOOLS_ALL:
        if category:
            steps.append({"name": f"pick_{tool}", "do": [("tap_label", category)], "wait": 1.5, "expect": HOME})
        steps.append({"name": f"open_{tool}", "do": [("tap_label", title)], "wait": 2.0, "expect": HOME})
        steps.append({"name": f"close_{tool}", "do": [("tap_label", "Tools")], "wait": 2.0, "expect": HOME})
        if category:
            steps.append({"name": f"unpick_{tool}", "do": [("tap_label", "All tools")], "wait": 1.5, "expect": HOME})
    return {
        "summary": "Tools: open + close every tool (13), first-open pass then warm pass",
        "screenshots": False,
        "start": HOME,
        "setup": [("tap_label", "Tools"), ("sleep", 6), ("expect", HOME)],
        "warmup": 0,
        "inner": 2,
        "steps": steps,
        "teardown": [("tap_label", "All tools"), ("sleep", 1), ("tap_label", "Home"), ("sleep", 2)],
    }


BASE = {
    "tools-all": _tools_all(),
    "home-tabs": {
        "summary": "Home tab bar switches Home -> Apps -> Tools -> Home (taps located from uiautomator dump)",
        "screenshots": False,
        "start": HOME,
        "setup": [("tap_label", "Home"), ("sleep", 2)],
        "warmup": 1,
        "inner": 4,
        "steps": [_tab("Apps", "to-apps"), _tab("Tools", "to-tools"), _tab("Home", "to-home")],
        "teardown": [],
    },
    "home-pages": {
        "summary": "Home widget pages: swipe to page 2 and back, then Customize -> Done (page render, widgets, edit mode)",
        "screenshots": False,
        "start": HOME,
        "setup": [("tap_label", "Home"), ("sleep", 2), ("expect", HOME)],
        "warmup": 1,
        "inner": 3,
        "steps": [
            {"name": "to-page2", "do": [("swipe_left", None)], "wait": 2.0, "expect": HOME},
            {"name": "to-page1", "do": [("swipe_right", None)], "wait": 2.0, "expect": HOME},
            {"name": "customize", "do": [("tap_label", "Customize")], "wait": 2.0, "expect": HOME},
            {"name": "done", "do": [("tap_label", "Done")], "wait": 2.0, "expect": HOME},
        ],
        "teardown": [],
    },
    "personal-home": {
        "summary": "Personal Home of the operator test person (a teen: three cards) coming in and leaving again; "
                   "no camera. 'Who's there?' must be on",
        "screenshots": False,
        "start": HOME,
        "test_person": True,
        "setup": [("tap_label", "Home"), _who(seedTestPerson=True, testRole="TEEN"), ("sleep", 2),
                  _who(simulate="shared"), ("sleep", 2), ("expect", HOME)],
        "warmup": 1,
        "inner": 5,
        "steps": [
            {"name": "arrive", "do": [_who(simulate="personal")], "wait": 1.5, "expect": HOME, "frame_ms": True,
             "after": [("expect_personal", True)]},
            {"name": "leave", "do": [_who(simulate="shared")], "wait": 1.5, "expect": HOME, "frame_ms": True,
             "after": [("expect_personal", False)]},
        ],
        "teardown": [_who(clearTestPerson=True), ("sleep", 1)],
    },
    "cc-layer": {
        "summary": "Control Center the way the household opens it: Home header 'Home Control' (in-window layer), "
                   "an idle look at the Map (continuous plan animation shows as frames), then Back to Home",
        "screenshots": False,
        "start": HOME,
        "setup": [("tap_label", "Home"), ("sleep", 2), ("expect", HOME)],
        "warmup": 1,
        "inner": 3,
        "steps": [
            {"name": "open", "do": [("tap_desc", "Home Control")], "wait": 3.0, "expect": HOME},
            {"name": "map-idle", "do": [("sleep", 0.1)], "wait": 3.0, "expect": HOME},
            {"name": "back", "do": [("key", "BACK")], "wait": 2.5, "expect": HOME},
        ],
        "teardown": [],
    },
    "cc-open": {
        "summary": "Control Center open (fleet open_control_center, Map) and BACK to Home",
        "screenshots": False,
        "start": HOME,
        "setup": [("sleep", 1)],
        "warmup": 0,
        "inner": 1,
        "steps": [
            {"name": "open", "do": [("fleet", CC_OPEN)], "wait": 3, "expect": CC, "flags": CC_FLAGS},
            {"name": "back", "do": [("key", "BACK")], "wait": 3, "expect": HOME, "flags": CC_FLAGS},
        ],
        "teardown": [("sleep", 2)],
    },
    "cc-switch": {
        "summary": "Control Center Map -> Alerts via the read-only 'door is open' row, and BACK to Map",
        "screenshots": False,
        "start": HOME,
        "setup": [("fleet", CC_OPEN), ("sleep", 5), ("expect", CC), ("locate", DOOR_ROW)],
        "warmup": 1,
        "inner": 4,
        "steps": [
            {"name": "to-alerts", "do": [("tap_desc", DOOR_ROW)], "wait": 3, "expect": CC, "flags": CC_FLAGS},
            {"name": "back", "do": [("key", "BACK")], "wait": 3, "expect": CC, "flags": CC_FLAGS},
        ],
        "teardown": [("key", "BACK"), ("sleep", 4), ("expect", HOME)],
    },
    "settings-open": {
        "summary": "Settings open from Home's header button (located from uiautomator dump), BACK to Home",
        "screenshots": True,
        "start": HOME,
        "setup": [("sleep", 1)],
        "warmup": 0,
        "inner": 1,
        "steps": [
            {"name": "open", "do": [("tap_label", "Settings")], "wait": 2.5, "expect": SETTINGS,
             "after": [("screenshot", "settings")]},
            {"name": "back", "do": [("key", "BACK")], "wait": 4, "expect": HOME},
        ],
        "teardown": [],
    },
    "cc_return": {
        "summary": "Isolated Control Center -> Home RETURN frame (the in-window 45->1ms target); median over the inner loop",
        "screenshots": False,
        "start": HOME,
        "setup": [("sleep", 1)],
        "warmup": 1,
        "inner": 4,
        "steps": [
            {"name": "open", "do": [("fleet", CC_OPEN)], "wait": 3, "expect": CC, "flags": CC_FLAGS},
            {"name": "return", "do": [("key", "BACK")], "wait": 3, "expect": HOME, "flags": CC_FLAGS},
        ],
        "teardown": [("sleep", 2)],
    },
    "settings2home": {
        "summary": "Isolated Settings -> Home RETURN frame; median over the inner loop",
        "screenshots": False,
        "start": HOME,
        "setup": [("sleep", 1)],
        "warmup": 1,
        "inner": 4,
        "steps": [
            {"name": "open", "do": [("tap_label", "Settings")], "wait": 2.5, "expect": SETTINGS, "flags": CC_FLAGS,
             "frame_ms": True},
            {"name": "return", "do": [("key", "BACK")], "wait": 3, "expect": HOME, "flags": CC_FLAGS, "frame_ms": True},
        ],
        "teardown": [],
    },
    "screensaver-household": {
        "summary": "Real dream on household photos (Somnambulator), long window, photo_beat attribution",
        "screenshots": False,
        "start": HOME,
        "setup": [],
        "warmup": 0,
        "inner": 1,
        "steps": [{"name": "change", "do": [("dream", None)], "poll": HOUSEHOLD_WINDOW_S, "beats": True,
                   "warmup_poll": 40}],
        "teardown": [("home", None), ("sleep", 5)],
    },
    "rotation": {
        "summary": "Mini emulation (1280x800 @160, auto-rotate off): fleet orientation portrait <-> landscape",
        "screenshots": False,
        "start": HOME,
        "session": [("mini", "landscape")],
        "setup": [("sleep", 1)],
        "warmup": 1,
        "inner": 3,
        "steps": [
            {"name": "to-portrait", "do": [("orientation", "portrait")], "wait": 3.5, "expect": HOME},
            {"name": "to-landscape", "do": [("orientation", "landscape")], "wait": 3.5, "expect": HOME},
        ],
        "teardown": [("orientation", "forget"), ("sleep", 2)],
    },
    "rotation-tab-after": {
        "summary": "Mini emulation (1280x800 @160): turn, then tap the next Home tab 0.6 s / 3 s after the turn; "
                   "frame times of the tab switch",
        "screenshots": False,
        "start": HOME,
        "session": [("mini", "landscape")],
        # Tab targets for both turns, located while nothing is measured (the tab bar moves on a turn).
        "setup": [("orientation", "portrait"), ("sleep", 3.5), ("expect", HOME), ("locate", "Home"),
                  ("orientation", "landscape"), ("sleep", 3.5), ("expect", HOME), ("locate", "Home"),
                  ("tap_label", "Home"), ("sleep", 2)],
        "warmup": 0,
        "inner": 2,
        "steps": [_tab_after_turn(*plan) for plan in _TAB_AFTER_PLAN],
        "teardown": [("orientation", "forget"), ("sleep", 2)],
    },
    "ota-update": {
        "summary": "Wireless update one official release behind -> latest via fleet /update/ota check + install; "
                   "phase timings, what restarted",
        "screenshots": False,
        "start": HOME,
        "ota": True,
        "setup": [],
        "warmup": 0,
        "inner": 1,
        "steps": [],
        "teardown": [],
    },
    "uiautomator-overflow": {
        "summary": "uiautomator dump of each listed screen; flags nodes wider than the screen / h-scrollable",
        "screenshots": False,
        "start": HOME,
        "setup": [],
        "warmup": 0,
        "inner": 1,
        "steps": [],
        "audit": AUDIT_SCREENS,
        "teardown": [("home", None), ("sleep", 2)],
    },
}


def _settings_page(page):
    if not page.replace("-", "").replace("_", "").isalnum():
        raise KeyError(f"bad settings page id: {page}")
    open_page = {"action": "open_screen", "screen": "settings", "page": page}
    return {
        "summary": f"Settings page '{page}' via fleet open_screen, BACK to Home",
        "screenshots": True,
        "start": HOME,
        "setup": [("sleep", 1)],
        "warmup": 0,
        "inner": 1,
        "steps": [
            {"name": "open", "do": [("fleet", open_page)], "wait": 2.5, "expect": SETTINGS,
             "after": [("screenshot", f"settings-{page}")]},
            {"name": "back", "do": [("key", "BACK")], "wait": 4, "expect": HOME},
        ],
        "teardown": [],
    }


def _tool_cycle(arg):
    """Open one Tools-tab tool from the library and close it, warm (owner request 2026-12-03).

    [arg] is the tool's description line as shown on its library card (unique, e.g. "Wake up on
    your schedule."), optionally prefixed "<category>/" to pick a category tab first for tools
    below the fold. The tool is closed by tapping the Tools dock tab (BACK is refused on Home);
    with a tool open the dock tab is the only "Tools" label on screen.
    """
    category, sep, desc = arg.rpartition("/")
    if not desc.strip():
        raise KeyError(f"bad tool description: {arg}")
    pick = [("tap_label", category), ("sleep", 1.5)] if sep else []
    unpick = [("tap_label", "Tools"), ("sleep", 1), ("tap_label", "All tools"), ("sleep", 1)] if sep else []
    return {
        "summary": f"Tools: open '{desc}', 2 s, close via the Tools tab",
        "screenshots": False,
        "start": HOME,
        "setup": [("tap_label", "Tools"), ("sleep", 2.5)] + pick + [("expect", HOME)],
        "warmup": 1,
        "inner": 4,
        "steps": [
            {"name": "open", "do": [("tap_desc", desc)], "wait": 2.0, "expect": HOME},
            {"name": "close", "do": [("tap_label", "Tools")], "wait": 2.0, "expect": HOME},
        ],
        "teardown": unpick + [("tap_label", "Home"), ("sleep", 2)],
    }


def _screensaver_pinned(mode):
    if not mode.isalnum():
        raise KeyError(f"bad screensaver mode: {mode}")
    return {
        "summary": f"Generated test source pinned to '{mode}' ({PIN_INTERVAL_S} s); changes forced by left swipes",
        "screenshots": True,
        "start": HOME,
        "setup": [("test_source", mode), ("sleep", 1), ("screenshot", f"pinned-{mode}")],
        "warmup": 0,
        "inner": 5,
        "steps": [{"name": "change", "do": [("swipe_left", None)], "poll": 12, "beats": True, "skip_first": False}],
        "teardown": [("test_source", None), ("sleep", 3), ("home", None), ("sleep", 3)],
    }


def _mini(orientation, inner_name):
    if orientation not in MINI_SIZES:
        raise KeyError(f"mini-size orientation must be one of {sorted(MINI_SIZES)}")
    inner = get(inner_name)
    return {**inner, "summary": f"{inner['summary']} at Mini size {MINI_SIZES[orientation]} @160",
            "session": [("mini", orientation), *inner.get("session", [])]}


def _audit(screens):
    names = tuple(s for s in screens.split(",") if s)
    unknown = [s for s in names if s not in AUDIT_SCREENS]
    if unknown or not names:
        raise KeyError(f"unknown audit screens {unknown}; known: {', '.join(AUDIT_SCREENS)}")
    return {**BASE["uiautomator-overflow"], "audit": names}


PARAMETRIC = {
    "settings-page": ("settings-page:<page id>", _settings_page),
    "screensaver-pinned": ("screensaver-pinned:<mode>", _screensaver_pinned),
    "mini-size": ("mini-size:<portrait|landscape>:<scenario>", lambda arg: _mini(*arg.split(":", 1))),
    "uiautomator-overflow": ("uiautomator-overflow:<screen,screen>", _audit),
    "tool-cycle": ("tool-cycle:[<category>/]<tool description>", _tool_cycle),
}


def get(name):
    """The scenario dict for [name] (KeyError with a helpful message when unknown)."""
    head, sep, arg = name.partition(":")
    if not sep:
        if name in BASE:
            return BASE[name]
        raise KeyError(f"unknown scenario '{name}'; see `bench.py scenarios`")
    if head not in PARAMETRIC or not arg:
        raise KeyError(f"unknown scenario '{name}'; see `bench.py scenarios`")
    try:
        return PARAMETRIC[head][1](arg)
    except TypeError:
        raise KeyError(f"bad arguments for {PARAMETRIC[head][0]}") from None


def listing():
    rows = [(n, s["summary"], s["screenshots"]) for n, s in BASE.items()]
    rows += [(usage, "parametric", None) for usage, _ in PARAMETRIC.values()]
    return rows
