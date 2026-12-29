# Fleet management

`FleetAgentService` — an optional always-on WiFi service for managing a Portal over the network,
without reaching for a USB cable each time.

## What it's for

Run a few Portals around the house and you don't want to plug each one in to make a change. The
fleet agent lets a laptop tool talk to a Portal over WiFi to:

- **deploy and update apps**
- **push config**
- **browse files**
- **read logcat**

## Why an in-app service (not adb-over-WiFi)

adb-over-WiFi can't auto-survive a reboot on these non-root Android 9/10 Portals — the TCP port
is a root-only system property (see [Hardware limitations](../limitations.md)). An app foreground
service comes straight back: `ensureRunning` is called from app start and the boot receiver, the
same hooks that re-assert the screensaver, so the agent is reachable again after a power-cycle
with **no USB and no root**.

## Security

The agent exposes an HTTP API (`FleetHttpServer` / `FleetRoutes`). Every request must carry
`Authorization: Bearer <token>` — a per-device token from `FleetConfig`; anything else gets a
`401` before any work happens. The routes are a pure **consumer** of existing app subsystems
(catalog, installer, settings); they add no install or catalog logic of their own.

!!! warning "The per-device token is a secret"
    Provisioning records each device (name, IP, agent token) to a host-side inventory under
    `provisioning/fleet/`, which is **git-ignored** — never commit it (the repo is public).

## Enabling it

Off by default — an un-provisioned device never opens a port. Enable it per device:

```bash
./provision.sh --fleet        # provision.ps1 -Fleet on Windows
```

You're prompted for a friendly name (e.g. "Living Room Left") unless you preset `FLEET_NAME`.
After a reboot the agent comes back on its own — nothing to re-arm. The default agent port is
`8723`.

## App update results

`POST /update` uses the existing Store update discovery and installer. A completed
batch retains `count` and the ordered `updated` package/result array, and adds
`installedCount` and `failedCount`. Overall `ok:true` requires every selected
package to report terminal `installed`. Failed, busy, paused, unknown and timeout
results remain visible and make the batch unsuccessful. Selected packages are
attempted once; there is no automatic retry or rollback.

Discovery and installation selection use one catalog snapshot. Malformed bodies,
missing selectors and an unready catalog are rejected before scanning. If the
discovery completion wait expires, the route returns `503` with
`update_check_unconfirmed` and installs nothing; a completed empty scan remains a
successful no-op. This completion check retains the Store's existing provider
scan semantics and does not independently prove every provider was reachable.

The CLI checks per-package receipts, including responses from older agents that
always report top-level success. A failed or incomplete batch exits with failure
while preserving its printed results.

## Notifications without MQTT

`POST /notify` takes the same payload as the [MQTT notify topic](smart-home.md#payload-fields) and answers with what
really happened. It needs the fleet token like every other route.

```bash
./fleetctl raw POST /notify '{"title":"Kitchen","message":"Dinner is ready","speak":"Dinner is ready"}' --device Kitchen
./fleetctl raw POST /notify '{"stop":true}' --device Kitchen
./fleetctl raw GET /notify --device Kitchen     # can it show and speak? makes no sound
```

```json
{"ok":true,"shown":true,"image":"not_requested","sound":"not_requested","speak":"off",
 "speakMessage":"Spoken announcements are off in Settings › Sounds on this Portal."}
```

`speak` is `queued`, `not_requested`, or the reason it was not said: `off`, `quiet_hours`, `do_not_disturb`, `in_call`,
`mic_in_use`, `jarvis_busy`, `volume_off`, `audio_busy`, `engine_not_answering`, `engine_paused`, `no_engine`, `no_voice`, `rate_limited`, `queue_full`,
`unconfirmed`. `sound` is `accepted`, `not_requested`, `do_not_disturb`, `quiet_hours` or `refused_source`. `image` is
`accepted`, `not_requested`, `not_shown` or `refused_source`; the card says so if an accepted one does not load. Nothing delivered answers 409 with `"error":"nothing_delivered"`.

While a smoke, leak, gas or carbon monoxide alert has the screen, a message waits and shows once that is over: the answer
is then `"shown":false,"waiting":true` with `shownProblem` `critical_alert_on_screen`.

`GET /notify` reports `speech.state` (`ready`, `no_engine`, `no_voice`, `engine_not_answering`, `engine_paused`), the engine's package,
the number of offline voices, and how the last announcement ended (`spoken`, `failed`, `stopped`, `timed_out`).

## What the photo screen really shows

`GET /screensaver` says what is switched on. `GET /screensaver/drawn` says what is on the screen:

```bash
./fleetctl raw GET /screensaver/drawn --device Kitchen
```

```json
{"ok":true,"drawn":{"state":"now","ageSeconds":0,"face":"immortal-classic","largeWeather":true,"largeWeatherSp":36,
 "highLow":true,"photoDate":true,"photosWithDate":4}}
```

`state` is `now`, `earlier` (the photo screen is covered or gone; `ageSeconds` says how long ago this was seen) or
`unknown` (no photo screen since Hearthpane started, or none seen since the current face started), which comes alone.
`face` is a built-in face's id, `none`, `flip-night`, `split-glance`, `hidden` (the face is hidden or behind the night photo, a web page or the ambient dashboard) or `other`.
The see-through welcome greeting is not counted as covering it.
`largeWeatherSp` is null when the large weather isn't drawn. Split glance keeps its weather at one size, so there
"Larger weather" shows as `highLow` only. `photosWithDate` counts the photos shown with a date since the face started; a photo that comes
round again counts again, and so does the date an ordinary caption shows with "Photo date" off.

It never returns the photo, its file name, its date or place, or a temperature. The screen is looked at only when asked
and once as it goes away, and nothing is stored.

## Memory health

Hearthpane samples memory every 15 minutes and reports `memoryHealth {status, reasons, values}`
in `/info` (the last sample) and `/diag` (sampled on request). A Portal is flagged
`restart_recommended` when system_server PSS is above 500 MB, swap free is below 15 %, or
MemAvailable is below 300 MB; Settings › About & Health shows one "Memory" row. system_server PSS
comes from ActivityManager's `am_pss` events-log lines (needs the kit's `READ_LOGS` grant) and is
judged only while under two hours old. `./fleetctl health` prints one line per Portal without
addresses. Hearthpane only flags: restart the Portal with `adb reboot` over USB.

## Timed rendering diagnostics

Developer mode provides an explicit, temporary `/perf` capture for Immortal's Activity
and owned Dream windows. The normal app runs without a frame collector thread or frame
listeners. No capture is persisted or resumed after an app restart.

From `provisioning/`, with an existing registered device:

```bash
./fleetctl dev on --device Kitchen
./fleetctl raw POST /perf '{"action":"start","durationSec":60,"phase":"slideshow"}' --device Kitchen
./fleetctl raw GET /perf/state --device Kitchen
./fleetctl raw GET /perf --device Kitchen
./fleetctl raw POST /perf '{"action":"stop"}' --device Kitchen
```

`durationSec` must be an integer from 10 to 900 and defaults to 60. `phase` labels
an observation; it does not navigate or filter windows. Supported labels are `all`,
`home`, `apps`, `tools`, `settings`, `slideshow`, `launch` and `idle`. Starting replaces
the previous session; stopping or expiry retains its final in-memory results. Only
start requires developer mode; authenticated reads and stop remain available.

Use authenticated GET `/perf/state` for repeated ownership and cleanup checks. It reads
live capture identity, phase, deadline, sampling state, collector state and listener counts,
without serializing metrics or sampling memory. It shares the same expiry handling as the
full report and does not cache the response or create a collector. It is read-only; POST
returns 405. A closed capture can still have listeners awaiting asynchronous cleanup, so
verify `collectorRunning == false` and `activeListeners == 0` as well as `active == false`.

Results include observed frame counts, callback drops, first-draw and steady-frame
budget exceedances, 0.25 ms histogram percentiles, timing components and memory sampled
on explicit reads. Percentiles in the overflow bucket return a lower bound of 500 ms
rather than a fabricated exact duration. Refresh budgets use the window's display.
At most 24 live windows and 128 host histograms are admitted; rejected counts are visible.

Expiry stops accepting frames at the monotonic deadline, removes observers/listeners
and quits the collector asynchronously. A screen-wake/lifecycle check handles delayed
main-thread timers after sleep. A `202 completion_unconfirmed` response means a command
began but its completion was not confirmed within the response deadline: inspect GET
`/perf/state` before retrying. `503 capture_command_not_applied` means it did not begin or failed.

These are **host Window timings**, not compositor-delivered FPS. They do not measure
Chrome's frames, arbitrary website readiness, Dialog windows, system surfaces, or all
WebView/compositor work. First draws are separated because initialization often exceeds
a steady frame budget. Read requests, an active collector and development builds add
measurement overhead; use comparable capture conditions when assessing improvements.
