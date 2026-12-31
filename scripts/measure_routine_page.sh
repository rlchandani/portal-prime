#!/usr/bin/env bash
# What two quiet minutes of the picture routine page cost, before and after a change (emulator only, silent).
#
#   scripts/measure_routine_page.sh emulator-5554 before-debug.apk after-debug.apk
#
# Both APKs need the preview's `ticking` and `minutes`. Order: before, after, after, before, in both layouts of the Mini,
# for a routine of 5 and of 60 minutes: 16 runs, about 45 minutes. Prints frames and CPU ms per run and exits 1 (drop
# the change) if any of the four pairs has less than 50 % fewer frames.
set -euo pipefail

APP=com.immortal.launcher.debug
PAGE=$APP/com.immortal.launcher.RoutineTakeoverPreviewActivity
SETTLE_S=20
QUIET_S=120
MIN_FEWER_PERCENT=50

[ $# -eq 3 ] || { sed -n '2,9p' "$0"; exit 2; }
SERIAL=$1 BEFORE=$2 AFTER=$3
case $SERIAL in emulator-*) ;; *) echo "emulators only, not $SERIAL" >&2; exit 2 ;; esac
[ -f "$BEFORE" ] && [ -f "$AFTER" ] || { echo "APK not found" >&2; exit 2; }

on() { adb -s "$SERIAL" shell "$@" </dev/null | tr -d '\r'; }
restore() { on am force-stop "$APP" || true; on wm size reset || true; on wm density reset || true; }
trap restore EXIT

# utime + stime, fields 14 and 15, after the name in brackets.
cpu_ticks() { on cat "/proc/$1/stat" | sed 's/.*) //' | awk '{ print $12 + $13 }'; }

# run <apk> <minutes>: sets FRAMES and CPU_MS
run() {
  local pid from to hz drawn front
  adb -s "$SERIAL" install -r -d "$1" </dev/null >/dev/null
  on am start -W -S -n "$PAGE" --ei kids 2 --ei cards 5 --ez ticking true --ei minutes "$2" >/dev/null
  sleep "$SETTLE_S"
  pid=$(on pidof "$APP" || true); hz=$(on getconf CLK_TCK || true); hz=${hz:-100}
  [ -n "$pid" ] || { echo "the page isn't running" >&2; exit 2; }
  on dumpsys gfxinfo "$APP" reset >/dev/null
  from=$(cpu_ticks "$pid")
  sleep "$QUIET_S"
  to=$(cpu_ticks "$pid")
  drawn=$(on dumpsys gfxinfo "$APP")
  FRAMES=$(awk '/Total frames rendered:/ && !seen { print $4; seen = 1 }' <<<"$drawn")
  [ -n "$FRAMES" ] || { echo "no frame count" >&2; exit 2; }
  front=$(on dumpsys activity activities)
  grep -q "Resumed.*RoutineTakeoverPreviewActivity" <<<"$front" || { echo "the page wasn't in front" >&2; exit 2; }
  CPU_MS=$(( (to - from) * 1000 / hz ))
}

verdict=0
on wm density 160
for size in 1280x800 800x1280; do
  on wm size "$size"
  for minutes in 5 60; do
    before=0 after=0 cpu_before=0 cpu_after=0
    for which in before after after before; do
      if [ "$which" = before ]; then
        run "$BEFORE" "$minutes"; before=$((before + FRAMES)); cpu_before=$((cpu_before + CPU_MS))
      else
        run "$AFTER" "$minutes"; after=$((after + FRAMES)); cpu_after=$((cpu_after + CPU_MS))
      fi
      echo "ROUTINE_PAGE size=$size minutes=$minutes build=$which frames=$FRAMES cpu_ms=$CPU_MS seconds=$QUIET_S"
    done
    [ "$before" -gt 0 ] || { echo "nothing was drawn before: not a measurement" >&2; exit 2; }
    fewer=$(( (before - after) * 100 / before ))
    echo "ROUTINE_PAGE size=$size minutes=$minutes fewer_frames_percent=$fewer limit=$MIN_FEWER_PERCENT" \
      "cpu_ms_before=$((cpu_before / 2)) cpu_ms_after=$((cpu_after / 2))"
    [ "$fewer" -ge "$MIN_FEWER_PERCENT" ] || verdict=1
  done
done
[ "$verdict" -eq 0 ] && echo "KEEP" || echo "DROP"
exit "$verdict"
