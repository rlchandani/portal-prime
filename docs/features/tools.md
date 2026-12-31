# Tools

`ToolsActivity` — a **Tools** tile on the home grid opens a single screen that gathers the small
utilities Immortal ships. Some open their own full-screen Activity; the lighter ones open as an
in-page overlay hosted on the Tools screen itself.

Everything here is **keyless and on-device** — no accounts, and the couple of tools that reach the
network use free, keyless public endpoints.

## What's on the Tools screen

| Tool | What it does |
| --- | --- |
| **Cameras** | Full-screen live view of a saved **RTSP** camera feed, played through Android's native video stack (no extra libraries). Add and name cameras with their RTSP URL; tap one to view. (`CameraViewerActivity`) |
| **Countdowns** | Days until birthdays and events, shown as chips on the home screen (`🎂 Birthday · 12 days`). Each event has a label, emoji, and date; a year of `0` repeats every year, otherwise it's a one-off. (`CountdownSettingsActivity`) |
| **Lamp** | Turns the panel into a full-screen warm-white light — a nightlight, reading light, or fill light. Brightness and warmth sliders, plus a red night-light mode; the screen is forced bright and kept awake. Opens with the brightness, warmth and red light last used on this Portal; it never turns on by itself. (`LampActivity`) |
| **Bedtime story** | Public-domain children's tales in large, calm text, read aloud with Android's text-to-speech. No network. (`ToolsStoriesContent`) |
| **Intercom** | Talk to another Portal on your Wi-Fi — one-way sound from one room to another, streamed directly between devices with no server. If the connection drops it says so, sounds an alert and reconnects. Not a safety device: do not rely on it to watch over anyone. Needs microphone permission the first time. (`IntercomActivity`) |
| **Alarm** | One main alarm and up to five others, once or on chosen days. With *Skip the next ring* on (Settings › Alarms & Wake, off by default, per Portal) a repeating alarm gets **Skip next**: it stays quiet once and then rings as usual; **Undo** brings the ring back. If in doubt it rings. A sunrise light is not skipped. |
| **Timers** | Kitchen timers with a live countdown. |
| **Leave a note** | A sticky note or a quick voice memo, left on the device for the next person. With *Show the note from Tools on Home* on (Settings › Home Screen, off by default, per Portal, Experimental) a saved note also shows on Home until it is dismissed, cleared or 4:00 AM; the text stays in Tools. |
| **Converter** | Units and currency. Opens on the last category and units used on this Portal. |
| **ISS passes** | When the International Space Station next flies over your location. |
| **Aurora outlook** | The northern-lights chance for your location. |
| **Speed test** | Check your internet speed (via Cloudflare). The last finished result stays, with its day. |

## Where things are configured

- **Cameras** and **Countdowns** keep their saved list on the device (add/remove from the tool
  itself). Countdowns you add appear as chips on the home screen as well.
  The list shows a camera's name and host; the password in its address has dots until *Show password*.
- The remaining tools have no persistent settings — you open them, use them, and leave.

These are separate from the [Settings](launcher.md#settings) screen: the Tools screen is a *launcher*
for utilities, not a settings surface.
