# Launcher

`HomeActivity` — the home screen that replaces the Portal's stock launcher.

A fullscreen app grid with a clock/date/weather header and an optional charge indicator
(shown only on the Portal Go, which has a battery). It's designed for a landscape touchscreen
and is fully navigable by remote on the [Portal TV](portal-tv.md).

![The Immortal home screen — a fullscreen app grid with a clock, date, and weather header](../img/home.png)

## The grid

- **App grid** — your installed apps, fullscreen.
- **Folders** — in Manage mode, drag one app onto another to make a folder. Name them, rename
  them, and drag apps back out, just like a phone.
- **Manage mode** — remove apps (tap the ✕) and organise the grid.

## Header

- **Clock / date / weather** — weather is keyless (Open-Meteo + IP geolocation). If the detected place is
  wrong, search for your city under **Settings → Widgets → Weather → Location** (also keyless). The
  choice is shared by the household's Portals and also drives sunrise and sunset, ISS passes, auroras
  and prayer times.
- **Chance of rain** (**Settings → Widgets → Weather**, off by default, Experimental) adds today's highest chance of
  rain beside the high and low on the Weather card, from the forecast it already has. It is set per Portal, and a card
  too small for it shows none.
- **Weather in full** (same place, off by default, Experimental, per Portal) opens a sheet from a tap on the Weather
  card: 7 days with their chance of rain, and the next 12 hours, from the forecast the card already has.
- **Source and age under headlines** (**Settings → Widgets → News**, off by default, Experimental, per Portal) adds a
  line such as "BBC · 2 h" under each headline of your own feeds on the News card. The age is left out when the feed
  gives no date. The card lists as many headlines as before; fewer are in view at once.
- **The coming week** (**Settings → Widgets → Calendar**, off by default, Experimental, per Portal) opens a sheet from a
  tap on the Calendar card: the events of the next 7 days with their end time and place, from the feed the card already
  read. Like the card it is hidden while guests are here, and it closes when a personal or Family Home appears. An event
  marked private always shows as "Private" with only its time. Marked private means: its title starts with the word
  "Private", also after a name ("Maya: Private: dentist"), or has a 🔒 or the tag `#private` anywhere. A calendar app's own "private" setting is not read.
- **Tomorrow card in the evening** (**Settings → Home Screen**, off by default, Experimental, per Portal) shows a
  "Tomorrow" card beside the greeting from 18:00 to 23:00. A tap opens tomorrow's events, the high, low and chance of
  rain, and the first alarm that will ring (a skipped one is left out). Nothing is asked from the internet until then. The
  X hides it for that evening. An event marked private shows only its time. The card and its sheet are gone while guests
  are here or a personal or Family Home is up, and an open sheet
  closes at midnight or when you leave Home. While it is open it follows a changed alarm and reads the rest again every
  10 minutes.
- **Later buttons on a due reminder** (**Settings → Home Screen**, off by default, Experimental, per Portal) adds
  "In 10 min" and "In an hour" to the banner of a due reminder, wherever that banner may show the title. The new time
  goes to every Portal and the phone, and the reminder announces itself again then by the usual rules.
- **Timers you use often** (**Settings → Home Screen**, off by default, Experimental, per Portal) gives a timer that was
  named and started twice on this Portal's Home its own button ("Pasta 10 min") on the Timers card and its page: at most
  three, most used first, as many as the card has room for. Touch and hold a button to remove it (it asks first). Timers
  started by voice, on the phone or in Tools don't count. The names stay on this Portal; switching off forgets them.
- **Reminders and birthdays in the briefing** (**Settings → Alarms & Wake**, off by default, Experimental, per
  Portal) adds two short sections to the household's Good morning page: Home reminders due today or overdue, and birthdays
  and other countdowns that are today or tomorrow, three of each and then how many more; today's come
  first. The page follows changes while it is open. A person's reminders, and
  anything marked private, never show there; nor does either section while guests are here. The spoken briefing is unchanged.
- **Now-playing mini-player** — a compact cover-art + play/pause control that appears whenever
  something is playing on the device, sourced from the device's own media session
  (`NowPlayingHub`). It stays out of the way when nothing's playing. See
  [Multi-room audio & now-playing](multi-room-audio.md).
- **App switcher** — a top-bar control (`AppSwitcherActivity`) that lists your recently-used
  apps so you can hop between them without returning to the grid.
- **"hey" voice button** — an optional mic button for push-to-talk to your voice assistant. It
  appears only when the companion wake-word app is explicitly enabled and installed, and is
  supported on **first-gen Portals only** — see [Alexa & voice](../guides/voice-alexa.md).

## Tiles

- **Screensaver** button (top-left) — jump straight into the [photo frame](screensaver.md).
- **Manage** button (bottom-right) — enter Manage mode.
- **Calls** tile — a green tile that bridges to the stock dialer/contacts for WhatsApp and
  Messenger calling.
- **Tools** tile — opens the [Tools](tools.md) screen: cameras, timers, notes, a converter, a
  reading lamp, an intercom, and more.
- **Help** tile — a friendly, non-technical [walkthrough](#help-tour).

Countdown events you add in [Tools → Countdowns](tools.md) also appear on the grid as chips
(`🎂 Birthday · 12 days`).

The **Countdown** widget (Experimental, under **More** in "Add a widget") shows the nearest countdown large ("in 12 days",
"tomorrow", "today") and the next two below it when there is room. A tap opens **Settings → Widgets → Countdowns**, where
you add and change them. It is hidden while guests are here, like the calendar, and only appears on Home when you add it.

The **Question of the day** widget (Experimental, also under **More**) asks one quiz question a day. A tap shows the answer
on this Portal only; another tap, or midnight, hides it. The 30 questions are built in, need no internet, and start again
after 30 days. Portals in the same time zone show the same question. It only appears on Home when you add it.

## World clock

The **World clock** widget shows up to four places' local times. Choose them in **Settings → Widgets → World clock**:

- **Search any city or country** (Experimental). The Portal's own time zone data answers as you type, without the
  internet, for every zone city and country plus a few hundred large cities that share a zone (Seattle, Osaka). A country
  lists all of its zones. **Search online** looks up smaller places with Open-Meteo's keyless geocoder; the name you typed
  is sent only when you tap it.
- **Rename** a clock ("Mum") or leave the name empty to show the city again. Long names shrink or wrap; they are never cut.
- There is one clock per time zone: picking a second city in the same zone offers to rename the clock instead.

The **Digital world clock** widget (Experimental, under **More** in "Add a widget") shows the same clocks and names as a
grid of large digital times that fills the slot, with "Tomorrow" or "Yesterday" where it is another day.

Times follow each place's own daylight-saving rules. Meta stopped updating the Portals' time zone data in 2020, so the app
carries the current IANA rules (public domain) and uses them while they are newer than the Portal's own. The Portal's own
clock still follows the system.

## Wallpaper

The background behind the grid is a wallpaper mode you pick in Settings (`WallpaperConfig`):

- **Dark** (default) and a set of **gradient** presets.
- **Bundled photos**.
- **Sky** — a full-screen gradient driven by the real sunrise/sunset for your location: dawn pinks,
  midday blue, dusk orange, and a near-black night, refreshed through the day.
- **Star field** — the actual night sky for your latitude and longitude and the current time
  (~60 of the brightest stars, with the lines of Orion, the Big Dipper, and Cassiopeia), fading in
  through twilight.
- **Screensaver** — use your chosen [screensaver](screensaver.md) as the wallpaper too.

## Sounds & input

- **Touch sounds** — an optional soft click on taps, toggled under **More features** in Settings.
  (For chimes and spoken time, see [Ambient & sound](ambient-sound.md).)
- **Back action** — an optional accessibility service (`ImmortalBackGestureService`, listed as
  *Hearthpane Back* in Android's Accessibility settings) that goes back in any app when it gets the
  `com.immortal.launcher.BACK` broadcast, and routes a back-to-home to *Immortal's* home rather than
  the Portal's stock launcher. It adds no swipe gesture.

## Settings

`ImmortalSettingsActivity` is the on-device Settings screen, and every Immortal feature is reachable
from it — the screensaver and clock, [sounds and the wake-light](ambient-sound.md), the welcome
overlay, wallpaper, [almanac packs](screensaver.md#ambient-almanac-calendar-packs), and
touch sounds. Each setting is rendered from a single declarative registry, so the same
control appears here and on the [phone remote](remote.md), and can never quietly drift out of sync.

## Help tour

`HelpActivity` is a friendly, non-technical walkthrough shown on a Help tile (and once on first
launch), so anyone can pick up a revived Portal without instructions.
