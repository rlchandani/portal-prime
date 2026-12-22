# Screensaver & photo frame

`PhotoDreamService` / `PhotoFrameController` — a photo frame with stock-style
clock/battery/date/weather widgets that doubles as the Portal's screensaver.

In the idle screensaver, swipe to change photos and tap to exit. In the deliberate
Photos viewer, tap to reveal Previous, Pause/Resume, Next, Adjust and Done.

**Swipe photos** (Settings > Photo Frame > Photos, off by default, Experimental) makes the photo follow the
finger. In the styles drawn by the web engine the next or previous photo slides in beside it, on the same two
layers a dissolve uses; the filmstrip keeps its own way of moving. In Smart frame, Portrait pair, Whole photo
and the Gallery styles the photo gives a little and the next one fades in. The photo changes from a quarter of
the screen, or 12 % at speed; a shorter brush, a second finger or turning back leaves it. With animations
turned off in Android nothing follows the finger and letting go still changes the photo. The rules are in
`PhotoSwipe.kt`, the movement in `assets/screensaver/scheduler.js`.

**Photo date** (Settings > Photo Frame > On top of photos, off by default, Experimental) shows the day the photo on
screen was taken, small, where the photo caption sits. It comes only from the camera's own record in the photo (EXIF
`DateTimeOriginal`); edit, scan and file dates are not used, and neither are dates from an album service, which fall
back to the upload day. A photo without one shows nothing, a pair shows a date only when both share it, and walls of
photos show none. The "years ago today" badge stays, above
the date; where both don't fit, the badge wins. The place line keeps its own switch (**Show where photos were taken**). See
`PhotoCaptureDates.kt`.

**Larger weather** (same place, off by default, Experimental) writes the temperature in large type on its own line
under the clock, with today's high and low beside it, on the faces that show the weather; the flip clock and photos
without a clock stay as they are. Split glance keeps its approved size and adds the high and low. It makes one
Open-Meteo request in place of the small weather's, for the same location (chosen or automatic) and unit.

![The photo-frame screensaver showing a large clock over a landscape photo](../img/screensaver.png)

## Return to a pinned app

Open an app and navigate to the page you want to keep, such as your Home Assistant
browser dashboard. Swipe down to reveal the Portal's system top bar, then tap the
**pin** button. A blue pin means that app's current session is selected. Tap it
again to unpin.

Immortal's photo screensaver can cover that session. Tapping the screensaver
reveals the existing app window; Immortal does not launch the app, navigate to its
URL or create another browser view. A system interruption of Immortal's photo
screensaver uses a continuation curtain above the same app. The paired remote's
screensaver and Back actions use this same return path.

Home or deliberately opening another app ends the pin. It is a runtime session,
not an Android kiosk lock: it does not survive an Immortal/device restart, and
Android or a browser may independently destroy or reload an app. A detected lost
session shows a local message with **Go Home** rather than silently reopening it.
The photo source, sleep and overnight settings still apply. This return path is
implemented for Immortal's photo Dream and its continuation curtain.

## Photo presentation

Choose a style in **Settings → Photos → Screensaver style**:

- **Smart frame** shows one photo with a gentle dissolve and optional slow motion.
  It is the default for new installations.
- **Portrait pair** places two distinct adjacent portrait photos side by side.
  A single portrait or a landscape photo displays on its own.
- **Whole photo** shows the entire image without panning or cropping, on a
  charcoal matte.

**Gentle photo motion** and **Keep people in frame** are available for Smart frame
and Portrait pair. People framing analyzes small photo copies on the device and
caches face boxes for later presentations. It uploads no photos. When analysis
is not ready, no face is found, or all faces cannot safely fit into a moving crop,
the whole photo remains visible. Face detection cannot guarantee that every face
will be found.

In the Photos viewer, **Adjust** pauses the image so you can drag it and set the
zoom. **Save position** remembers that photo's framing without editing the
original file; **Cancel** restores the previous composition and pause state.
**Show whole photo** resets the adjustment to its uncropped position.

Previously selected Classic and WebView styles remain available under advanced
styles and keep their saved IDs. The native styles retain the existing photo
sources, video support, clock/calendar overlays and sleep policy.

## Clock faces

Choose a screensaver clock face from a face picker (`FacePickerActivity`): **flip clock**,
**big**, **bold**, or **minimal**, each with size options.

## Digital-clock screensaver

`DigitalClockConfig` / `DigitalClockDreamService` — an alternative screensaver that shows a large,
customisable clock **instead of** the photo frame. Turn it on from the **Clock** settings screen
(`ClockSettingsActivity`) and Immortal swaps the active screensaver to it automatically; a
non-drag tap exits.

- **Style** — classic, flip, bold, neon, seven-segment, or analog.
- **Colour**, **font**, **size**, **position**, **background**, and **glow** — all pickable, with a
  live preview. Show the date and/or seconds as you like.
- Anti-burn-in slowly drifts the clock so a static display doesn't mark the panel.

With this off, the screensaver is the [photo frame](#photo-sources) below; with it on, it's the
clock. Everything else on this page (overnight behaviour, presence, welcome overlay) applies to
whichever is showing.

## Photo sources

Point the frame at whatever you like — most sources can be set up **from your phone** (pair the
[phone remote](remote.md) via its QR code, then use its *Set up photo source & calendar* panel), so
you don't type URLs and credentials on the Portal:

| Source | Notes |
| --- | --- |
| Your own folder | Photos **and** videos from the device's own storage. EXIF rotation is honoured. |
| iCloud shared album | Paste a shared-album link (supports Apple's newer CloudKit link format). |
| [Immich](https://immich.app/) | A self-hosted photo library. Photos **and** videos (with "Play videos" on), from an album or the whole library. |
| Network share (SMB) | A file server on your LAN. |
| WebDAV | Any WebDAV server. |
| Web page | Pull images from any web page. |
| Built-in feed | Keyless (Lorem Picsum; Unsplash-ready with a key). Requests photos at the device's actual resolution/orientation so they're sharp on every model. |

For Immich, WebDAV and SMB, **Store media on this device** saves fetched photos
within the existing storage limit and reuses them on later loops. SMB photo
copies are kept separate for each server, share and account. SMB still connects
to list the album at startup and may read caption metadata from the server;
saved copies do not provide offline album discovery.

**Show where photos were taken** (Settings > Photo Frame > On top of photos, per Portal, on by default) names the
place in the caption of folder and SMB photos in the native and Classic styles. The name comes from BigDataCloud,
which is sent the photo's location rounded to two decimals (about 1 km), over https. Names are kept in memory only
and never logged. Off, or in Guest mode, the location isn't read, nothing is sent, and a place on screen goes at
once (`PhotoPlaces.kt`).

## Presence-aware behaviour

The screensaver cooperates with the Portal's camera-based presence detection so it can run as a
**permanent frame** while someone's around (and on mains power). On the battery-powered
**Portal Go**, an optional "sleep when nobody's around" setting saves power.

Immortal can't read Meta's presence signal directly (see
[Hardware limitations](../limitations.md)), so it infers presence from the system's own
dream/sleep lifecycle. The design notes go deep on this:
[Multi-room audio → Presence](../design/multi-room-audio.md).

## Overnight night clock

During an overnight window the screensaver can show a **dimmed clock** instead of going fully
dark — and a deliberate tap inside the window wakes the device for normal use, returning to
sleep a short while after you stop interacting.

When a dark window ends, a Portal set to **Always on** lights up again with its photo frame. One that
follows presence stays dark until someone comes in.

## Welcome-back overlay

When the screensaver starts, Immortal can show a brief **welcome-back overlay**
(`WelcomeConfig`) — a time-of-day greeting ("Good morning", optionally with your name), the clock,
and the date, optionally spoken aloud. It auto-dismisses after a few seconds. Turn it on with the
**Welcome screen** toggle in the screensaver's Display settings, and tune the greeting, name, and
timing on the **Welcome** settings screen (`WelcomeSettingsActivity`).

## Ambient almanac & calendar packs

The photo frame's dashboard can carry an **ambient almanac** line — a quiet daily fact fed by
installable, keyless, on-device **calendar packs** plus a quote of the day (`CalendarPacks`,
rendered by `PhotoFrameController`). Enable **Advanced settings**, then open **Advanced → Almanac**
on the [Settings](launcher.md#settings) screen (all off by default). These lines appear in the
**Classic** screensaver’s **Ambient dashboard**; the Almanac page links to Slideshow settings
for those prerequisites. The same switches are available in the browser remote’s advanced settings:

| Pack | Adds |
| --- | --- |
| **Romanian name-days & Orthodox feasts** | Today's Orthodox feast and the name-days for the day. |
| **Irish holidays** | Bank holidays and saints' days (St Patrick's, St Brigid's…). |
| **Prayer times** | The next daily Islamic prayer time for your location. |

Each pack contributes a line only when it has something for the day, and everything is computed
on-device — no keys, no accounts. Prayer times use the location resolved for weather.
