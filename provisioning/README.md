# Portal Provisioner

A one-double-click setup tool that turns a connected Meta Portal into a custom device:
installs your client app, replaces the home screen and screensaver, pre-grants permissions,
and enables installing other apps directly on the device. A matching restore tool puts
everything back.

The owner never touches a terminal — they plug in a USB-C cable, accept one prompt on the
Portal, and double-click.

> **New here?** The full walkthrough — with the prompts you'll see, how to verify it worked,
> screenshots, and troubleshooting — is at <https://starbrightlab.github.io/immortal/provisioning/>.
> This file is the same steps for when you only have the downloaded folder in front of you.

## For the end user

1. **Enable ADB on the Portal** (one time): Settings > Debug > **ADB Enabled**.
2. **Connect** the Portal to the computer with a USB-C cable.
3. **Double-click**:
   - macOS: `Provision-Portal.command`
   - Windows: `Provision-Portal.bat`
4. When the Portal shows **"Allow USB debugging?"**, tap **Allow** (check "Always allow").
5. Wait for "Done." Setup also verifies Calls and remote-control access after Immortal starts.
   If it reports that controls need attention, follow the repair guidance below.
   To undo: double-click `Restore-Portal` (`.command` / `.bat`).

> macOS may warn that the file is from an unidentified developer. Right-click → Open the first
> time, or remove the quarantine flag: `xattr -d com.apple.quarantine Provision-Portal.command`.

> **Windows: "unblock" the downloaded files first.** Windows marks files downloaded from the
> internet as blocked, which makes the PowerShell script error out. After extracting the release,
> right-click the provisioning folder (or the individual files inside it) → **Properties** → check
> **Unblock** at the bottom → OK. Or do it in one PowerShell command from inside the folder:
> `Get-ChildItem -Recurse | Unblock-File`. (Thanks to a community member on Reddit for the tip.)

No Android tools required — if `adb` isn't found, the script downloads Google's official
platform-tools automatically into this folder.

### Check Calls and remote controls later

Setup checks system-settings permission, whether Immortal's accessibility service is enabled,
and whether Android has connected that service. Merely being listed as enabled is insufficient.
The check reports these controls only; **Settings > Device > About & device health** checks other
capabilities such as screen-off, app installation and now-playing access.

If a connection cannot be verified, check **Settings > Device > About & device health**.
Use **Reconnect controls** when that page offers it. Some Meta firmware omits service IDs from its
accessibility diagnostic; setup then checks the exact Immortal service's received system binding.
If system-settings permission is missing, re-run setup from the connected computer.

These commands repeat the access check without installing, launching, granting or changing settings:

```bash
./provision.sh --check-access              # macOS / Linux
powershell -ExecutionPolicy Bypass -File provision.ps1 -CheckAccess   # Windows
```

The existing `--status` / `-Status` report includes the same check. A dedicated access check exits
with code 0 when verified and code 1 when access is missing or could not be verified.

## What it does (and how to change it)

Steps, in order: install client APK → push photos → grant permissions → enable on-device
installs → freeze OS updates → set launcher → set screensaver. Each step is toggleable in
`config.env`:

| Key | Meaning |
|---|---|
| `PKG`, `HOME_ACTIVITY`, `DREAM_SERVICE` | Your client app's package and components |
| `SET_LAUNCHER`, `SET_SCREENSAVER`, `DISABLE_VERIFIER`, `DISABLE_OTA` | `true`/`false` per step |
| `PERMISSIONS` | Runtime permissions to pre-grant |
| `PREINSTALL_FDROID`, `PREINSTALL_APKS` | Apps to pre-install during setup (see below) |
| `APK_GLOB` | Which APK to install (drop yours in `apks/`) |
| `ASSET_DIR` | Photos pushed to the frame (first becomes `frame.jpg`) |
| `RESTORE_ALEXA`, `INSTALL_ALEXA_WAKE_WORD` | First-gen Alexa restore and the separate opt-in wake-word helper |
| `DEBLOAT_PACKAGES`, `DEBLOAT_PROTECTED` | Opt-in Meta debloat list for `--debloat`, and the packages it must never disable (see `docs/guides/portal-debloat.md`) |

To ship your own app instead of the sample, replace `apks/app-debug.apk`, drop photos in
`assets/`, and update `PKG`/`HOME_ACTIVITY`/`DREAM_SERVICE` in `config.env`.

### On-device installs

For Immortal's App Store and self-update to install apps on the Portal at all,
provisioning **disables Meta's package verifier** (`com.facebook.appverifier`),
which otherwise blocks non-allowlisted installs, and **grants Immortal the
install-source permission** (`REQUEST_INSTALL_PACKAGES`) over ADB — the Portal's
on-device "install unknown apps" toggle is non-functional, so it can't be enabled
by hand. Installs then go through Android's standard `PackageInstaller`: the store
hands the APK to the system installer, which shows its confirm dialog.

On the **Gen-1 Portal+** (Android 9) that confirm dialog is broken out of the box —
a Meta Runtime Resource Overlay (`com.facebook.aloha.rro.niu.android`) re-themes it
white-on-white, so the text and buttons are invisible. Provisioning **disables that
overlay**, making the dialog readable again — and unlike a running helper, the change
persists across reboots (the framework stores overlay state in
`/data/system/overlays.xml`). It's applied with `cmd overlay disable` (immediate, no
reboot), gated to API < 29, and reversed by `--restore`. Newer Portals (API ≥ 29) have
a working dialog and ship no such overlay, so this step is skipped on them.

```bash
./provision.sh --overlay-fix       # macOS/Linux (apply the Gen-1 dialog fix on its own)
# powershell ... provision.ps1 -OverlayFix   # Windows
```

Prefer to leave the stock dialog alone? Set `DISABLE_INSTALLER_OVERLAY=false` in
`config.env` — but then the Gen-1 confirm dialog stays white-on-white and on-device
installs there won't be usable.

### Pre-installing apps

`PREINSTALL_FDROID` / `PREINSTALL_APKS` also install apps during setup via a
silent `adb install`, so every freshly provisioned Portal has a few useful apps
out of the box. You can run just this step later:

```bash
./provision.sh --apps          # macOS/Linux
# powershell ... provision.ps1 -Apps   # Windows
```

F-Droid entries are `id` or `id:versionCode` (pin the arm64 build for multi-ABI
apps like VLC). `PREINSTALL_APKS` are direct APK URLs for your own apps.

### WiFi fleet management

`ENABLE_FLEET=true` turns on Immortal's in-app **Fleet Agent** during setup: a
small foreground service the device runs so you can deploy/update apps, push
config, browse files, and read logcat **over WiFi**, from the
[portal-explorer](../../portal-explorer) "Fleet" view — no USB cable per device.
Because it's an app service it **survives a reboot**, which adb-over-WiFi can't
here (the TCP port is a root-only system property on these non-root Portals).
Provisioning records this device — name, IP, and the agent's auth token — to
`fleet/<serial>.json` for the laptop tool. (That folder holds secrets and is
gitignored.)

Both `fleetctl` and `room-fleet.py` accept UTF-8 registry files with or without
the leading byte-order mark written by Windows PowerShell 5.1. Unicode device
names and credentials are preserved, and reading a registry never rewrites it.
Endpoint refresh reads the same format before its existing private atomic update.

```bash
./provision.sh --fleet          # macOS/Linux: name + enable the agent, record the device
# powershell ... provision.ps1 -Fleet   # Windows
```

You're prompted for a friendly name (e.g. "Living Room Left") unless you preset
`FLEET_NAME`. After a reboot the agent comes back on its own — nothing to re-arm.

#### Calendar widget over the air

The screensaver's calendar widget is managed through the agent too, so you can
point a whole wall of frames at a calendar without touching each one. The agent
exposes a `/calendar` endpoint (bearer-token auth, like every fleet route):

```bash
TOKEN=$(jq -r .token fleet/<serial>.json)   # recorded by --fleet
DEV=http://<device-ip>:8723

# Read the current calendar config
curl -s -H "Authorization: Bearer $TOKEN" $DEV/calendar

# Push a public iCalendar (.ics) feed link and a display range
curl -s -X POST -H "Authorization: Bearer $TOKEN" $DEV/calendar \
  -d '{"url":"https://calendar.google.com/calendar/ical/…/basic.ics","range":"week"}'

# Turn the widget off again (clear the link)
curl -s -X POST -H "Authorization: Bearer $TOKEN" $DEV/calendar -d '{"url":""}'
```

`url` takes a Google "secret address in iCal format" or an Apple iCloud
public-calendar / `webcal://` link (empty string clears it). `range` is one of
`day`, `3day`, `week`, or `agenda` (unknown values fall back to `day`). Both
fields are optional in a POST, so `{"range":"agenda"}` re-ranges without
re-sending the link. The response echoes the stored config plus `provider` and a
`supported` flag (whether the link looks like a fetchable feed). Pushes apply
**live** — the running photo frame reloads the calendar on its next refresh, no
reboot or re-dream needed.

#### Screensaver over the air

The whole photo-frame configuration is managed the same way, via a `/screensaver`
endpoint (GET reads it, POST pushes a partial update — only the fields you send
change). Recognised fields mirror the in-app Screensaver settings: `enabled`,
`source` (`default`; `folderPath`/`albumUrl` set the folder/URL sources), `fit`
(`fill`/`fit`), `intervalSec`, `albumRefreshMin`, `shuffle`, `includeVideo`,
`showNowPlaying`, `batterySaver`, `presenceMode` (`ALWAYS_ON`/`PRESENCE`),
`idleSleepMin` (0 = never), and the overnight window (`overnightEnabled`,
`overnightStartMin`, `overnightEndMin`, minutes-from-midnight). Display changes take
effect on the next screensaver cycle (as in the in-app settings); `enabled` and the
overnight window apply immediately. The calendar widget keeps its own `/calendar`
endpoint above. The `fleetctl` CLI below wraps all of this.

#### Dev mode + local builds (iterate over WiFi)

When you're hacking on Immortal itself, you don't want to cut a GitHub release for
every change — and you don't want the device's official self-updater to clobber your
test build. Dev mode + the local-install path handle both:

```bash
./fleetctl dev on  --device "Living Room"      # pause the official self-updater
./fleetctl dev update ./app/build/outputs/apk/release/app-release.apk --device "Living Room"
./fleetctl dev status --device "Living Room"
./fleetctl dev off --device "Living Room"       # resume official updates
```

`dev update` enables dev mode (unless `--no-pause`), pushes the local APK to the
device, and installs it over Immortal via the same silent path the store uses — no
cable, no `version.json`, no catalog/versionCode gate. `--package`/`--path` override
the defaults (`com.immortal.launcher` and a temp path in the app's files dir).
An unconfirmed pause or upload stops that device before subsequent stages. The
command continues to other selected devices, returns failure overall and never
automatically retries a stage.

**Sign with the same key.** An in-place update is signature-checked by Android, so
your local build must be signed with the **same key** as the installed Immortal (the
release key in `keystore.properties` — see the top-level README's *Releasing*) or
the install is rejected. Reinstalling the same `versionCode` is fine; a *lower*
versionCode is a downgrade and needs an uninstall first. On the device side this is
just a flag (`/dev`) and a local-path option on `/install`. The local-path install
is **only honoured while dev mode is on** (otherwise `/install` returns
`403 dev_mode_required` and the token can still only install known catalog apps) —
`dev update` enables it for you. Dev mode itself pauses `UpdateManager` and nothing
else.

For registered rooms, the host helper can request a specific Immortal screen
after it verifies the installed APK:

```bash
python3 room-fleet.py deploy /path/to/signed.apk --device "Living Room" \
  --package com.immortal.launcher.debug --after-install screensaver
```

`deploy` first copies and hashes the local APK into a private temporary directory.
Every selected room receives that same copy, even if the original file changes or
is deleted while deployment is running. The copy is removed when the group attempt
ends, including failures and interruptions. Allow disk space for one extra APK.

`--after-install home` opens Immortal Home; the default `leave` sends no navigation
request. These options apply only when replacing the running agent's own package.
They reuse the existing fleet token and do not select Android's default Home app.
This is useful if replacement uncovers Android's Home chooser. A return request
is bounded to ten seconds and is never retried automatically. If its completion
is unclear, the helper reports **screen return unconfirmed**, retains the verified
installation result, continues other rooms and exits nonzero. A dispatch
acknowledgment still needs a separate foreground-screen check; it does not promise
that replacement has no intermediate flicker or that automatic OTA updates use
this host-helper behavior.

#### The `fleetctl` CLI

`fleetctl` is a fast, **zero-dependency** CLI — a single-file Rust program (standard
library only, no crates) that drives the agent for you so you don't hand-write
`curl` calls. It's in the same native-code spirit as the Portal's own hand-rolled
HTTP, compiles to a small static-ish binary, and starts instantly. Build it once:

```bash
rustc -O fleet.rs -o fleetctl     # no Cargo needed; or:
cargo build --release             # produces target/release/fleetctl
```

The CLI rejects interrupted HTTP responses before reporting success or replacing
a downloaded file. Known JSON commands also require a complete object with
literal `ok:true` and unique fields; HTTP 200 alone is insufficient. Opaque
`raw`, file and text responses retain HTTP-only status checks.
For app updates, the CLI also validates the complete per-package batch, even on
older agents that send `ok:true` with failed entries. The `count` must match the
distinct result entries, and every installation must report `installed`.
`update --check` requires a complete discovery array with package/version entries.
Supplied ports must be integers from 1 to 65535. For `--host` targeting, invalid
`--port` values stop before requests; invalid registry ports do the same.
They do not fall back, wrap or truncate. `agentPort` takes priority over the
legacy `port` field; the default 8723 applies when both are absent. An invalid port in any
token-bearing registry entry stops registry-based commands before fanout, so
valid rooms cannot receive a partial command. Explicit host targeting bypasses
the registry.
Legacy zero-length procfs diagnostics require a clean close;
ordinary files still require their declared length. Run the local transport gates
against a freshly built binary on macOS/Linux:

```bash
rustc --test fleet.rs -o /tmp/fleet-tests
/tmp/fleet-tests
IMMORTAL_FLEET_CLI="$PWD/fleetctl" python3 test_fleet_http.py -v
IMMORTAL_FLEET_CLI="$PWD/fleetctl" python3 test_fleet_ports.py -v
python3 test_room_fleet.py -v
```

It reads the same `fleet/<serial>.json` files that `--fleet` records, so you can
target devices by name:

```bash
./fleetctl devices                       # list registered Portals
./fleetctl info --device all             # identity/version/state for every device
./fleetctl apps --device "Living Room"   # catalog + what's installed
./fleetctl install org.videolan.vlc --device all
./fleetctl update --check                # dry-run: what has updates
./fleetctl update --all --device all
./fleetctl dev on --device "Living Room"            # pause official self-update
./fleetctl dev update ./app/build/outputs/apk/release/app-release.apk --device "Living Room"
./fleetctl dev off --device "Living Room"           # resume official self-update
./fleetctl calendar set --url 'https://…/basic.ics' --range week --device all
./fleetctl calendar off --device "Living Room"
./fleetctl screensaver get --device "Living Room"
./fleetctl screensaver set --enabled true --fit fill --interval 45 --shuffle true --device all
./fleetctl screensaver set --overnight true --overnight-start 22:00 --overnight-end 07:00 --device all
./fleetctl screensaver set --album-url 'https://www.icloud.com/sharedalbum/#…' --device all
./fleetctl push ./frame.jpg /sdcard/Android/data/com.immortal.launcher/files/frame.jpg
./fleetctl pull /sdcard/some.log ./some.log
./fleetctl ls /sdcard/Android/data/com.immortal.launcher/files
./fleetctl logcat --lines 200 --device Kitchen
./fleetctl diag --device all
./fleetctl action reaffirm --device all  # re-assert launcher/screensaver ownership
./fleetctl raw POST /calendar '{"range":"agenda"}'   # call any endpoint directly
```

Pick a target with `--device NAME|serial|all` (a single registered device is used
by default). To reach a Portal that isn't in the registry, skip it with
`--host <ip> --token <token> [--port 8723]`. Point at a different registry folder
with `$IMMORTAL_FLEET_DIR`.

**What it can and can't touch.** The agent runs as the *app* user, so the CLI
reaches everything the agent exposes — installing/updating apps, reading and
writing files on shared and app-external storage (`push`/`pull`/`ls`/`cat`),
Immortal's own config and the screensaver calendar, logcat, and diagnostics. It is
**not** a full adb shell: it can't read other apps' private data dirs or run
`pm` / `appops` / `settings` directly — those need the shell user (a USB adb run or
the provisioning kit). Nor can it list, read or write Immortal's own private data
(`shared_prefs`, `databases`, `files`, `no_backup`, ...) or its fleet manifest:
those routes answer `403 protected_path`; settings move only through the sealed
backup and import below. The `raw` subcommand calls any endpoint the agent grows
later, so the CLI keeps working as the API expands.

#### Back up & restore a Portal (before a risky reinstall)

A clean reinstall — e.g. switching a Portal onto a build signed with a **different
key** (your own debug/release key instead of the one currently installed) — requires
an uninstall first, which **wipes that Portal's app data**: Immortal's config, its
saved credentials (Immich / SMB / WebDAV, multiroom user/pass, …), and the list of
apps you'd installed. `fleet-backup.sh` snapshots all of that first, and
`fleet-restore.sh` puts it back afterward.

```bash
./fleet-backup.sh                 # snapshot every registered Portal
./fleet-backup.sh "Portal Mini"   # …or one (by name or serial)
```

The backup command requires Python 3 (`PYTHON3=/path/to/python3` can select it)
with the `cryptography` package (`python3 -m pip install cryptography`), and
Hearthpane 1.275 or later. Each successful capture writes
`backups/<serial>/<timestamp>-<unique-id>/` with `info.json`, `apps.json` (the
installed-app list), `registry.json` (host/port/token) and `sealed-backup.json`:
the Portal's preferences, a few data files (household list, chores, reminders,
the phone companion store) and its household settings, **sealed on the Portal**
before they leave it.

How the seal works: the first run creates this Mac's **backup key** (RSA-3072) and
keeps the private half in the login Keychain (service `hearthpane-fleet-backup`), or
in `~/.config/hearthpane/fleet-backup-key` (mode `600`) when the Keychain isn't
available. Its public half is enrolled with each Portal (`POST /backup/key`). An
enrolment from the network only *proposes* the key: it becomes active when it is
confirmed over **USB**, which `fleet-backup.sh` does by itself when the Portal is on
adb (`adb -s <serial> shell am broadcast -a com.immortal.launcher.action.CONFIRM_BACKUP_KEY
--es keyId <id> -p <package>`; only the adb shell may send it). So a fleet token alone
can't point a Portal's backups at a key it holds. Each export (`POST /backup/export`)
is encrypted on the Portal with AES-256-GCM under a fresh data key, and that data key
is wrapped with RSA-OAEP-256 to the enrolled key: only this Mac can open it, and the
plaintext never touches the Portal's storage, the network or this disk. The script
opens every export in memory before calling the snapshot complete. **Keep the
backup key:** without it a sealed snapshot can't be restored. To move to a new Mac
key, clear the old one over USB (`... -a com.immortal.launcher.action.FORGET_BACKUP_KEY
-p <package>`) and run `fleet-backup.sh` again. Hearthpane 1.274 and later refuse
every `/fs/read` of the app's private data (preferences hold the household key, Home
Assistant and music tokens and the phone sessions), so plaintext preference
snapshots can no longer be taken. Hearthpane 1.277 and later also refuse every
`/fs/list` and `/fs/write` there (`403 protected_path`), under every alias of the
data directory (`/data/data/<pkg>`, `/data/user/<n>/<pkg>`, `/proc/self/root/...`,
`..` and symlinks): preferences come back only through the sealed import below.

`registry.json` holds the fleet token, so the `backups/` tree is git-ignored —
keep it private. New backup directories use mode `0700` and new files are created
under umask `077`. Existing backup parents must be directories owned by the current
user; symlink parents are rejected.

The command validates the success replies and the sealed export before replacing
the room's `latest` link. A failed capture removes its partial directory and
retains the previous snapshot. Other rooms continue, and any failed room makes the
command exit nonzero. Runs in the same second get distinct folders. This captures
preferences and install metadata, not photo files, other apps' data or an atomic
view of concurrently changing preferences. Never in a backup: the fleet token (a
restore keeps the freshly provisioned one), the backup key itself, and Who's there
face templates (sealed under a Keystore key a reinstall destroys; enrol faces again).

After reinstalling the new build and re-registering the agent
(`./provision.sh --fleet` over USB, which mints a fresh token):

```bash
./fleet-restore.sh "Portal Mini"                 # reinstall apps + restore prefs (then reboot it)
./fleet-restore.sh "Portal Mini" --prefs --dry-run   # open and check the sealed snapshot only
./fleet-restore.sh "Portal Mini" --config        # instead: re-apply only screensaver/calendar
./fleet-restore.sh "Portal Mini" --apps --dry-run # preview what would run
```

Restore requires Python 3 and exactly one registered Portal. It resolves
friendly names case-insensitively and rejects `all` or ambiguous serial/name
matches before any action, including dry-run. App restoration validates the entire saved `apps.json`
before any install or preference write. Selection is independent of JSON
formatting/key order and excludes both release and debug Immortal launchers.
Ambiguous duplicate JSON fields are rejected. Real commands use a private,
single-record registry copy for the run, then remove it on exit; changes to the
original registry cannot expand a restore to other rooms.
A real install must return literal success for the selected package with result
`installed`, then a fresh `/apps` reply must show that package installed. An
unconfirmed result stops the command before later app/pref operations, without
an automatic retry. Check the device's partial state before rerunning.
`--apps --dry-run` validates and prints the plan without contacting a Portal.
This reinstalls from the current catalog; it does not restore original APK bytes
or guarantee the former app version.

By default restore reinstalls the third-party apps that were present and restores
the saved preferences (full fidelity, including stored credentials). For a sealed
snapshot, the Mac opens and checks it in memory, then re-wraps only its 32-byte data
key to a one-time key the Portal makes for that import (`POST /backup/import`); the
Portal decrypts, validates (schema, size caps, allowlisted files, settings-sync scope
rules) and applies it through its preference store, then asks for a reboot. Scope:

| Restore onto | Flag | Applied |
|---|---|---|
| The Portal that made it | none | everything in the snapshot |
| The same serial after a reinstall with another signing key (the app's Android identity changes) | `--same-serial` | everything; you vouch it is the same Portal |
| Another Portal | `--cross-device` | household settings only, each checked like a settings-sync value; the room name, phone sessions, household key, tokens and data files stay behind |

`--cross-device` is for a Portal that is alone in its household. If it shares one with
other Portals, every setting the household ever changed goes back to the household's
value within moments, although the command says "restored". The rest stay different on
this Portal alone until somebody changes them on any Portal. The restore sends none of
them to the others; to change a setting everywhere, change it on one Portal. A Portal
that hasn't joined the household yet still joins as usual afterwards, and joining can send
its settings to the others. (Before 1.410 a restore could change every Portal.)

Chores, reminders and the household list are shared between Portals. A restore replaces
this Portal's copy only and keeps the entries' old versions, so whatever another Portal
has changed or deleted since wins when they next meet; the command says how many entries
that may be. A backup older than the Portals remember deletions (household list 30 days,
reminders 45) brings such entries back on every Portal. Reminders already due at the
restore don't ring again. When a restore fails, the Portal puts back what it had written.

If something was deleted by accident, add `--bring-back-deleted`: what is in the backup and
was deleted on this Portal since comes back on every Portal, as it was when it was deleted.
The command says how many entries that is and asks first, because those deleted on purpose
come back too. It can't undo a deletion this Portal has not heard of yet.

`--dry-run` opens and checks a sealed snapshot locally without contacting the
Portal. An older plaintext snapshot (`shared_prefs/*.xml`, taken before 1.275) can't
restore preferences: the Portal no longer accepts raw writes into `shared_prefs`, so
`--prefs` (and the default `--apps --prefs`) stops before any action and asks you to
take a sealed backup first (`./fleet-backup.sh` against a 1.275+ Portal that still
has its settings). From such a snapshot, `--apps` and `--config` still work: `--config`
re-applies only the endpoint-covered screensaver + calendar subset (no stored
credentials, no reboot). `--prefs`, `--apps`, and `--dry-run` can be combined as needed.

When `--config` is selected, restore parses the saved screensaver XML and freezes
both endpoint argument lists before any install or config call.
XML entities, Unicode, CDATA and multiline strings are decoded as literal
arguments. Malformed XML, duplicate selected keys or wrong selected field types
stop the run before any action. Each config command must exit successfully and
return one unambiguous JSON object with literal `ok: true` and no `error` field.
Unconfirmed replies stop later commands; an earlier successful command can
remain applied, so inspect the partial state before retrying. Response bodies
are kept in private scratch and removed on exit.

The existing subset policy still omits empty strings, explicitly selects only
the `default` source and submits nonempty folder/album values in the same order.
Those fields can change the active source through endpoint precedence; this is
not a guarantee that every saved source or setting is restored.
`--config --dry-run` validates and prints the decoded plan locally without contacting the
Portal.

Provisioning deliberately does **not** switch the Portal into raw adb-over-WiFi:
`adb tcpip` restarts adbd, which would stop Shizuku, and it doesn't survive a
reboot anyway. The agent is the persistent channel. If
you occasionally need a raw adb shell or scrcpy mirroring, enable it on demand
(it pauses those helpers until the next USB run / reboot):

```bash
./provision.sh --wifi-adb       # macOS/Linux
# powershell ... provision.ps1 -WifiAdb   # Windows
```

## Command line (optional)

```bash
./provision.sh            # provision
./provision.sh --status   # show current home / screensaver / install state / client
./provision.sh --restore  # undo
./provision.sh --debloat  # opt-in: disable unused Meta background apps
./provision.sh --undebloat  # turn them back on
```

Windows: `powershell -ExecutionPolicy Bypass -File provision.ps1 [-Status|-Restore|-Debloat|-Undebloat]`.

## What you should know

- **Enabling on-device installs is a security tradeoff.** It relaxes the device's default
  check that otherwise blocks installing apps that aren't signed by Meta. A production store
  should add its own package verification. Restore puts the default back.
- **Disabling OS updates (`DISABLE_OTA`)** stops Meta's updater (`alohaotasetup`) and update UI
  (`otaui`) via reversible `pm disable-user`, so a future OTA can't silently undo this setup or
  reset your launcher/screensaver. Portal is a discontinued line, so this mainly forgoes
  (unlikely) future patches; it's the right call to keep a provisioned device stable, but set
  `DISABLE_OTA=false` if you'd rather keep updates. Restore re-enables them.
- **This is a one-time, per-device step.** It requires the USB/ADB connection once. After
  that, the client app runs normally and can install/update other apps with a single on-screen
  tap — no computer needed again.
- **Reversible.** Restore puts the stock Aloha launcher and screensaver back and undoes the
  install changes. The client app is left installed (uninstall with `adb uninstall <PKG>`).
- Portal receives no further OS updates, so the provisioned state is stable.
