# Phone remote

Use a phone or tablet on the same Wi-Fi as a **remote control** for a Portal — navigation
buttons and an app launcher in a web page, with nothing to install on the phone. It rides on
the same always-on [fleet agent](fleet.md) that already manages the device over the network.

## What it does

- **Navigation buttons** — Back, Home, Recents, Power dialog.
- **Touchpad** — a trackpad on the phone moves a pointer drawn on the TV; tap to click, and ▲ ▼
  buttons scroll (one big swipe each — the Portal ignores a stream of tiny per-frame swipes, so a
  two-finger drag can't drive it). Works in **any** app (the Portal is a touchscreen, so a touch lands
  anywhere) — this is the universal navigation primitive.
- **Keyboard** — type on the phone; text lands in the focused field on the Portal (set / append /
  backspace / clear), no on-Portal typing.
- **Media controls** — a **Now Playing** tab mirrors whatever's playing on the Portal (any media
  app): album art, title/artist, a scrubber, and play/pause/skip/seek. It reads the device's media
  session — the same source as the on-TV header mini-player — so it works with any app, and across
  the device switcher you can control each Portal's playback from the phone. Album art comes from the
  session bitmap when present, otherwise the Portal resolves the metadata art **URI** (often a
  device-local `content://` the phone can't fetch itself) and relays it.
- **App launcher grid** — every launchable app on the Portal, tap to open.
- **Screensaver & calendar setup** — set the photo source (Immich / NAS / WebDAV / web / album /
  default feed) and the calendar feed from the phone, instead of typing URLs and credentials on the
  Portal. For Immich, "Load albums" lists the server's albums (fetched via the Portal) so you can
  pick one — or the whole library — from the phone. (This replaced the old standalone "set up from
  your phone" LAN form.)
- **Multiple devices** — one remote drives every Portal on your Wi-Fi. Other Portals are discovered
  automatically (mDNS); pick one from the device switcher and pair it with its on-screen PIN. The
  phone keeps a per-device token, so a token never crosses between Portals.
- **Presets** — user-defined one-tap macros: an ordered list of steps (launch an app, a nav key,
  type text, wait, or **push a screensaver setting**), built and edited right on the remote page.
  e.g. *"Movie night" = Home → launch the app*, or *"Photos = default feed + show now-playing"*.
  The screensaver step reuses the fleet's config path, so one tap can both drive input **and**
  reconfigure the device — the remote × fleet bridge.

Back/Home/Power go through the device's accessibility layer (see *How input works* below) and work
across all apps. **Recents** opens Immortal's own app switcher — the Portal has no system
overview, so the standard recents action is a no-op there; the in-app switcher is the working
equivalent. (Notifications and Quick settings are deliberately omitted: Meta's Portal SystemUI
ships no notification shade or quick-settings panel, so those actions do nothing.)

## Turning it on

On the Portal: **Settings → Remote → Control from your phone**. That enables the remote and shows
a **pairing screen** with a QR code and a 6-digit PIN. The remote is **off by default**.

On the phone: scan the QR (it opens the remote page and pairs automatically) or browse to the
address shown and type the PIN. Once paired, the phone keeps a session token and reconnects on
its own — pairing survives a Portal reboot.

To control more Portals, tap **+ Device** on the remote: it lists the others found on your Wi-Fi
(mDNS); pick one and enter the PIN from *its* Settings › Remote screen. Switch between paired
devices from the dropdown; **Forget** drops the current one.

### Reconnecting (pair one, restore all)

The phone keeps its device roster in the browser's local storage and reconnects silently on its
own. But that storage isn't forever — Safari evicts an un-installed site's storage after about a
week, a new phone or a private tab starts empty, and a changed Portal IP looks like a brand-new
site. To avoid re-pairing the whole fleet in those cases, each paired Portal keeps a **backup of
your roster**: when storage is lost, just pair **one** Portal again with its PIN and the rest come
back automatically. The phone re-uploads the merged roster to every Portal whenever it changes, so
the backups stay current (and a device you **Forget** is dropped from them too).

Best of all, the remote is an **installable web app** (PWA): from your browser's Share/menu choose
**Add to Home Screen** and it installs as a standalone "Immortal" app, with the app's own icon. An
installed app's storage isn't evicted the way a browser tab's is, so once installed you rarely lose
the roster at all — the per-Portal backup is just the safety net. The remote also asks the browser
for persistent storage on load (honoured on Chrome/Android), and a *Devices* tab tip points the way.

## Importing photos

In **Photos → Import photos**, choose files and one or both paired Portals. Each Portal has its own destination folder; changing the viewed Portal keeps the import destinations. JPEG, PNG, WebP and GIF files are supported up to 20 MiB each.

Results distinguish confirmed, failed, unconfirmed and unsent copies. **Cancel remaining uploads** stops queued files while an in-flight upload settles. **Retry definite failures** never repeats confirmed or unconfirmed copies. A filename collision can be renamed and retried for that one Portal; existing files are preserved. Refresh the relevant Portal to check an unconfirmed arrival. Dismiss the results explicitly before starting another batch. Keep the page open while importing.

## Security

- The remote is served by the fleet agent, which only accepts **LAN/loopback** peers.
- The page and PIN exchange are open on the LAN, but driving any input requires a **paired
  session token**. Pairing requires the **PIN shown on the Portal's screen**, so only someone in
  the room can pair. (The fleet bearer token also works, so the laptop CLI can drive it.)
- App icons are served unauthenticated (they aren't secrets), which keeps the token out of image
  URLs. Everything that reads the app list or sends input is authenticated.
- **Multi-device** keeps each Portal's token on the phone (paired per-device). A Portal never mints
  or shares another Portal's token itself — the phone is the only courier. The agent's
  CORS headers name only pages served from the home network or tailnet (private IPv4, CGNAT,
  `.local`, `.ts.net`), so one Portal's page can call the others and other websites cannot read
  replies. The LAN peer guard and the per-device token remain the real gates.
- **Roster backup** (reconnecting, above) stores the phone's token list on each paired Portal so the
  fleet survives a storage wipe. This is gated by the same PIN that pairing uses — reading the backup
  is no more powerful than walking up to each Portal and pairing it in person — but it does mean a
  Portal's app storage now holds the other Portals' session tokens, so it's a deliberate trade of a
  little blast radius for not re-pairing a wall of devices every week. Revoking (Settings › Remote)
  still drops a device's own sessions, and a stale restored token is forgotten on its first 401.

## How input works (and its limits)

The Portals are non-root Android 9/10. Raw key events (a real D-pad) **cannot** be injected: the
OS won't grant a normal app `INJECT_EVENTS` at all — it's a signature permission with no
`development` flag, so even `pm grant` refuses it ("not a changeable permission type"). Shizuku can
inject (its helper runs as the shell uid, which holds the permission) but that helper is started by
adb and dies on reboot, so it can't be the basis of a reboot-proof feature. Everything below
instead routes through an `AccessibilityService` (`BarWatchService`), which the remote enables
automatically (via `WRITE_SECURE_SETTINGS`) and which comes back on its own after a reboot:

- **Global actions** need no extra permission. Verified on a PortalGo, **Back / Home / Power**
  work; **Recents / Notifications / Quick settings** are accepted by the framework but no-op
  (Meta's Portal SystemUI has no overview, shade, or QS). So the remote exposes Back/Home/Power
  as global actions and routes **Recents** to the in-app app switcher instead.
- **Touchpad** is `dispatchGesture` (needs `canPerformGestures`, declared on the service) — a
  synthesized tap/swipe at the pointer's screen coordinates. Because the Portal is a touchscreen
  this drives *any* app, and it's reboot-proof. The pointer itself is drawn on the TV via a
  `TYPE_ACCESSIBILITY_OVERLAY` (the same overlay class the quick-button cluster uses). This is the
  reboot-proof replacement for a hardware D-pad: you point at what you want instead of stepping a
  focus highlight. (A focus-based D-pad via `focusSearch`/`ACTION_FOCUS` was tried and dropped — it
  no-ops on the Portal's Compose/custom UIs.)
- **Text** is set directly on the focused editable node (`ACTION_SET_TEXT`) — no IME swap. It works
  wherever an editable field has input focus; `/remote/text` reports whether it applied so the UI
  can hint "focus a field first".
- A live **screen mirror** isn't practical on these models (the accessibility screenshot API is
  Android 11+; `MediaProjection` needs a per-session consent dialog), so the remote follows the
  *TV-remote* model: you look at the TV, not the phone.

## API

All under the agent's port (default `8723`). `/remote/ui`, `/remote/manifest.webmanifest`,
`/remote/app-icon`, `/remote/pair`, `/remote/icon` and `/remote/art` are open on the LAN (no
secrets); the rest require `Authorization: Bearer <session-or-fleet-token>`.

| Method | Path | Purpose |
|---|---|---|
| `GET` | `/remote/ui` | The remote web page |
| `GET` | `/remote/manifest.webmanifest` | PWA manifest (installable home-screen app) |
| `GET` | `/remote/app-icon?size=…` | Immortal's launcher icon (PNG) for install/apple-touch-icon |
| `POST` | `/remote/pair` | `{"pin":"123456"}` → `{ok, token}` |
| `POST` | `/remote/whereis` | A paired phone recognises this Portal at a new address. Both prove the pairing without sending the token; anyone else gets 404 |
| `GET` | `/remote/apps` | Launchable apps `[{label, packageName}]` |
| `GET` | `/remote/icon?pkg=…` | App icon (PNG) |
| `POST` | `/remote/key` | `{"action":"…"}` — `back`/`home`/`power` (global action) or `apps` (in-app switcher) |
| `POST` | `/remote/launch` | `{"packageName":"…"}` → open an app |
| `POST` | `/remote/text` | `{"mode":"set\|append\|backspace\|clear","text":"…"}` → edit the focused field |
| `POST` | `/remote/cursor` | `{"dx":12.0,"dy":-4.0}` → move the on-TV pointer (relative px) |
| `POST` | `/remote/tap` | tap at the pointer (synthesized touch) |
| `POST` | `/remote/swipe` | `{"dx":0.0,"dy":-300.0}` → swipe from the pointer |
| `POST` | `/remote/scroll` | `{"dir":"up"\|"down"}` → page-scroll (one big center swipe) |
| `GET` | `/remote/nowplaying` | current track `{active, title, artist, album, durationMs, positionMs, playing, hasArt, artVersion}` |
| `GET` | `/remote/art` | current album art (PNG) — session bitmap, or a resolved metadata URI |
| `POST` | `/remote/media` | `{"action":"playpause\|next\|prev\|seek","positionMs":…}` → transport on the active session |
| `GET`/`POST` | `/remote/presets` | list, or replace with `{"presets":[{id,name,steps[]}]}` |
| `POST` | `/remote/preset` | `{"id":"…"}` → run a saved preset's steps in order |
| `GET` | `/remote/devices` | this device's name + mDNS-discovered peers `[{name,host,port}]` |
| `GET`/`POST` | `/remote/roster` | read or replace the phone's backed-up device roster `[{name,base,token}]` |
| `GET`/`POST` | `/remote/sources` | read or set the screensaver photo source + calendar feed |
| `POST` | `/remote/immich/albums` | `{"url":"…","key":"…"}` (blank → stored connection) → `{albums:[{id,name,count}]}` for the album picker |
