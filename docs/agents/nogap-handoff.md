# Zero-gap wake-to-command handoff

## Problem

Today a one-breath "Jarvis, what's the weather" loses or garbles the command. The
sequence is: Hearthpane hears the wake word → opens Jarvis's floating card → Jarvis
starts a *fresh* mic. Everything spoken between the wake word and Jarvis's mic going
live falls into the handoff gap and is dropped. The clipped audio even makes Gemini
mis-detect the language (it only gets the fragment "…ther today").

Hearthpane already keeps the mic warm after a wake (`WakeMic.bridge`, `BRIDGE_MS`),
but it **reads and discards** that audio. Jarvis already has a *connect buffer*
(`MicGate`) that holds mic frames captured while its socket connects and flushes them
in capture order ahead of the first live frame — but it only ever sees ~320 ms of
Jarvis's own late-starting mic, never the words spoken during the gap.

## Goal

The instant the wake word fires, capture everything spoken **after** it (plus a short
pre-roll **before** the trigger so the first phoneme is not clipped) and feed it to
Gemini Live as the *start* of the user utterance, then continue seamlessly with
Jarvis's own live mic. "Jarvis <request>" said once, no pause, no clipping, language
left on auto-detect.

## The audio timeline (why pre-roll + bridge both matter)

```
      wake word "Jarvis"            command "what's the weather"
  |===================|=================================================|
  ^                   ^                 ^                               ^
  t0-300ms         trigger(t0)      Jarvis mic live (~t0+300-500ms)   command ends
  |---pre-roll----|---------- Hearthpane captures ----------|--- Jarvis live mic ---|
```

- The detector fires at the **end** of the wake word, with latency, so ~300 ms of
  pre-roll before the trigger recovers the wake-word tail and the command's first
  phoneme.
- Jarvis's mic does not go live until its card is the top app and `AudioRecord` opens
  (~250-500 ms on Family — most of wake-to-listening). The command's first words are
  spoken *during* this window.
- Hearthpane's warm-mic bridge already runs across exactly this window and ends the
  moment it observes Jarvis recording (`jarvisRecording.watch { mic.stop() }`). So the
  audio Hearthpane captures (pre-roll → bridge end) is precisely the audio *before*
  Jarvis's mic is live. The seam is at "Jarvis mic live": **no gap, at most a tiny
  overlap** (overlap is strictly better than a gap — Gemini tolerates slight
  duplication; a gap clips a word).

## Cross-app transfer: FileProvider content Uri + per-launch read grant

On Android 10 Jarvis cannot read Hearthpane's private files, and
`MODE_WORLD_READABLE` is dead. The three candidates:

- **(a) world-readable file in Hearthpane's external dir** — not robust on Android 10:
  `Android/data/<pkg>` is sandboxed and cross-app raw-path reads are OEM/version
  dependent and need legacy storage. Rejected.
- **(b) localhost socket stream** — robust but adds a server thread, an accept loop,
  connection-timeout and never-connects failure modes, and a live-connection lifecycle
  race. The payload is a one-shot ≤4 s (~128 KB) buffer; a streaming socket is
  overkill. Rejected for this size.
- **(c) shared location** — needs storage permissions / MediaStore on Android 10.
  Rejected.

**Chosen: a FileProvider `content://` Uri carried in the existing launch intent with
`FLAG_GRANT_READ_URI_PERMISSION`.** This is the Android-correct cross-app transfer:

- Works across different signing keys (that is exactly what the grant is for), with
  **no storage permission** on either side.
- Private: the grant is per-launch and scoped to the one receiving task; the payload is
  only the command audio (no transcripts, no ids), a **single-slot** file
  (`files/nogap/handoff.pcm`) overwritten on every wake and deleted a few seconds
  after handoff — nothing accumulates, gone on uninstall, never backed up/uploaded.
- Small and simple: one-shot write at bridge end, bounded-retry read on Jarvis. No
  threads, no sockets, no connection failures.

### The handoff contract

- **File**: `getExternalFilesDir("nogap")/handoff.pcm` in Hearthpane
  (`/sdcard/Android/data/com.immortal.launcher/files/nogap/handoff.pcm`).
- **Format**: headerless RAW PCM, **16 kHz mono 16-bit little-endian** (identical to the
  detector input and to Jarvis's `PcmCaptureFormat`). No WAV header — Jarvis streams raw
  frames to Gemini.
- **FileProvider authority**: `${applicationId}.wake-handoff` (= `com.immortal.launcher.wake-handoff`),
  `grantUriPermissions=true`, paths in `res/xml/wake_handoff_paths.xml`
  (`external-files-path name="nogap" path="nogap/"`).
- **Intent extra** (added to the FloatActivity launch intent, alongside the existing
  `MODE_WAKE`): `com.portal.assistant.float.extra.WAKE_PCM` = the content Uri string.
  The Uri is also placed in the intent's `ClipData` so
  `FLAG_GRANT_READ_URI_PERMISSION` actually grants it (extras are not auto-granted).
- **Timing**: the Uri is a **fixed, deterministic path**, so it is put in the intent at
  wake time (t0) even though the file is written ~300-500 ms later at bridge end. Jarvis
  reads with a short **bounded retry** (up to ~1.5 s, matching `BRIDGE_MS`) to cover the
  race; if the file never appears it falls back to today's behavior.
- **Fallback / no-regression**: an older Hearthpane sends no extra; an older Jarvis
  ignores the unknown extra. A tap-open sends no `WAKE_PCM`. In all of these the prefix
  is empty and both sides behave exactly as today. The barge-in path is untouched.

## Hearthpane implementation

- **`NogapPlan`** (pure, JVM-tested): format constants, `PREROLL_MS = 300`,
  `CAP_MS = 4000`, `prerollCapacityBytes()`, `capBytes()`.
- **`NogapBuffer`** (pure, JVM-tested): a pre-roll ring (reuses the already-tested
  `MonitorRing`) plus a capped accumulator.
  - `feedPreroll(src, n)` while listening → ring (newest-last, drops oldest).
  - `trigger()` → snapshot the ring (the ~300 ms before the trigger) into the
    accumulator, switch to recording.
  - `feedCommand(src, n)` during the bridge → append up to `CAP_MS`, then stop.
  - `pcm()` → pre-roll + command, capped.
- **`NogapHandoff`** (thin Android glue): the fixed file/Uri, delete-stale-then-write,
  schedule a delayed delete; all I/O guarded so it can never crash the capture thread.
- **`WakeMic`**: an optional `Nogap` sink (mirrors the monitor). When present it feeds
  the pre-roll ring from the raw pre-AGC pcm each read (same spot the monitor uses,
  before the in-place gain), calls `trigger()` on the wake, feeds the **bridge** audio
  it used to discard, and writes `pcm()` at bridge end. Off (monitor mode, or no sink)
  it is byte-for-byte today's behavior.
- **`JarvisFloatLaunch` / `JarvisHandoff`**: add the `WAKE_PCM` extra + ClipData +
  read-grant flag to the wake float intent only.

## Jarvis implementation

- **`FloatRequest`**: decode a new `wakePcmUri: String?` from `EXTRA_WAKE_PCM`
  (JVM-tested round-trip).
- Thread it: `FloatActivity.trigger()` → `Trigger.Floating.wakePcmUri` →
  `TriggerExtras` round-trip → `AssistantEngine.start`.
- **`AndroidEnginePorts`** (has Context): `prefixFrames(uri)` reads the content Uri via
  `ContentResolver` (bounded retry for the write race), chunks into `MicGate.FRAME_MS`
  (40 ms / 1280-byte) frames. Returns empty on any failure → clean fallback.
- **`MicGate`** (pure, JVM-tested): a new **prefix** queue flushed *first*, ahead of the
  existing connect buffer and the first live frame. The prefix is held separately from
  the drop-oldest connect buffer so the command's opening words can never be dropped by
  the connect-buffer cap. Empty prefix = exactly today's ordering. This reuses the
  already-tested flush sequencing — it is an extension of the connect buffer, not a new
  mechanism.
- **Gain**: the prefix is injected pre-leveled (not multiplied by `MIC_GAIN`); level
  matching at the seam is an on-device tuning knob.
- **Language**: no `languageCode` is set anywhere and none is added — auto-detect stays
  (English / Hindi / Spanish).

## Latency path

wake trigger (t0) → `events.onWake` → arbitration (synchronous when alone) →
`openJarvisFromWake` builds the float intent with the **fixed** handoff Uri + grant and
`startActivity` (no wait on the file) → Jarvis `FloatActivity` opens (~300 ms) →
`AssistantEngine.start` reads the Uri (bounded retry; the file is finalized at bridge
end, ~coincident with Jarvis mic going live) → prefix frames seed `MicGate` → `backend`
connects → on first listening frame `MicGate` flushes **prefix → connect-buffer →
live**. The file write is a single ≤128 KB `writeBytes` (~1 ms) on the capture thread;
nothing on the open path blocks on it.

## What needs on-device tuning

- `PREROLL_MS` (300 ms start) — enough to recover the first phoneme without dragging in
  room noise before the wake word.
- Seam overlap vs. gap: how fast `jarvisRecording.watch` observes Jarvis recording sets
  how much the Hearthpane tail overlaps Jarvis's first live frames. Prefer a small
  overlap; tune `BRIDGE_MS` / the watch latency if the seam duplicates a syllable.
- Prefix gain matching (`MIC_GAIN` is 2.0× on live frames; the prefix is injected
  pre-leveled) — if Gemini keys off level, match it.
- `CAP_MS` (4 s) vs. how long a one-breath command runs before Jarvis's mic is live.

## Tests (pure logic, TDD)

- Hearthpane: `NogapPlanTest` (byte math, caps), `NogapBufferTest` (pre-roll window,
  wrap-around via `MonitorRing`, trigger snapshot ordering, cap enforcement, empty/short
  cases).
- Jarvis: `MicGateTest` additions (prefix flushes first, before connect buffer and live;
  prefix survives the connect-buffer cap; empty prefix = today's order),
  `FloatRequestTest` / `TriggerExtras` round-trip for the new extra.
</content>
</invoke>
