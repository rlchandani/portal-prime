# Jarvis wake-word personalization (“Teach Jarvis your voice”)

Status: **in progress** — capture flow shipped in code (commit 019f5528); training
pipeline being built; owner voice recording pending; model not yet bundled.

## §1 Why this exists

The bundled openWakeWord `hey_jarvis_v0.1` classifier is a general, synthetically
trained model. On the owner’s in-room, far-field, Indian-English voice it scores a
**peak of ~0.14** (measured 2026-11-28, normalized pipeline, unity gain) against a
`DEFAULT_THRESHOLD = 0.40`. So it effectively never fires for him at a normal
speaking distance/volume.

Two levers exist:

1. **Lower the threshold** toward his score band (~0.12–0.15). Cheap, but it pulls
   the gate down into the noise floor and inflates false wakes (TV, conversation).
   Not acceptable on its own.
2. **Personalize the classifier** on his actual voice so his “Hey Jarvis” scores
   *well* above a safe threshold while non-wake room audio stays low. This is the
   real fix and the path chosen by the owner.

A critical architectural fact makes (2) cheap: the runtime is **three frozen ONNX
stages** and only the last one is wake-word-specific — see §2.

### What is NOT the cause (ruled out)

- **Deaf engine.** Fixed separately in commit 4e7b845e: the mel stage must be fed
  audio normalized to ±1.0 (`raw_int16 / 32768`), not raw int16, and the front-end
  AGC must be off (amplifying already-normalized audio clips at ±1.0 and collapses
  the score, measured 0.14 → 0.0002). That fix restored detection to the 0.14 band;
  it did not, by itself, lift the owner over threshold. Personalization does.
- **Mic/permissions.** Confirmed working (`peakRms` tracks speech; mel/embedding
  stages produce sane magnitudes).

## §2 Runtime the trained model must drop into (do not change)

openWakeWord runs as three ONNX stages in
`app/.../jarvis/wake/OpenWakeWordWake.kt`:

| Stage | Model | Input | Output |
|---|---|---|---|
| 1 | `melspectrogram.onnx` | audio **normalized ±1.0**; mel scaled `x/10 + 2` | mel frames |
| 2 | `embedding_model.onnx` | 76-mel-frame window, stride 8 | one 96-d embedding |
| 3 | `hey_jarvis_v0.1.onnx` (**classifier head**) | last **16** embeddings `[1,16,96]` | `[1,1]` score in [0,1], **no sigmoid** applied by the app |

Stages 1 and 2 are generic and shared across all wake words. **Only stage 3 is
wake-word-specific.** Personalization = retrain stage 3 only, preserving the exact
input (`[1,16,96]` of embeddings, input name `x.1`) and output (`[1,1]`) signature,
so the new `.onnx` drops in with no runtime changes.

Training-data domain MUST match the runtime: 16 kHz mono, normalized ±1.0 before
the mel stage, unity gain. (The stale Nov-23 `wouldfire-*` monitor snippets were
captured post-AGC at gain 23–32 under the old pre-normalization pipeline — wrong
domain, discard for training.)

## §3 On-device capture — “Teach Jarvis your voice” (shipped)

Entry point: **Settings › Jarvis › “Teach Jarvis your voice”**
(`JarvisSettings.kt` → `WakeCaptureActivity`). Guides the owner through an ordered
prompt set (`WakeCapturePlan`):

- 30× “Jarvis” takes + 20× “Hey Jarvis” takes (positives), 2 s each.
- A near-miss set (hard negatives — similar-sounding phrases).
- 60 s of room sound (ambient negatives).

Clips: 16 kHz mono 16-bit WAV + a sidecar JSON per take (`WakeCaptureWriter`),
stored app-private under `getExternalFilesDir("wake-capture")` =
`/sdcard/Android/data/com.immortal.launcher.debug/files/wake-capture/`
(`WakeCaptureStore`). Copied off over USB (`adb pull`); **nothing is uploaded**,
nothing logged beyond counts. 200 MB quota, 30-day retention.

### §3.2 Owner gate & consent (`WakeCaptureAccess`)

The screen records the owner’s own voice, so it opens **only when the person in
front is the single recognised adult owner** — a personal, not shared, view. A
shared view, a guest, a child/teen, nobody recognised, or several people in view
all lock the screen. Consent is asked **every session, never remembered**.

## §4 Training pipeline (being built)

> Goal: consume the §3 clips + synthetic/augmented data and the frozen stage-1/2
> ONNX models, train a stage-3 classifier head with the §2 signature, export ONNX,
> and **validate on held-out real clips** proving the owner’s score clears a safe
> threshold before bundling.

**To be finalized from the openWakeWord training recipe research (in progress).**
Hard constraints already fixed by §2:

- Reuse the bundled `melspectrogram.onnx` + `embedding_model.onnx` to compute
  embeddings for every clip — do NOT retrain stages 1–2.
- Head must emit `[1,16,96] → [1,1]`, no sigmoid in-app (final layer produces the
  probability), input name `x.1`.
- Must run free (local CPU on the dev Mac, or free Colab if a step needs GPU).
- Validation: run held-out real “Hey Jarvis” clips through stages 1–3 with the new
  head and report the score distribution vs the stock 0.14 baseline.

## §5 Rollout

1. Build+install a capture-capable build (the installed 1.338 lacks the capture
   activity). ONE install, safe window.
2. Owner records (owner-gated; ~5–10 min, fresh/rested voice).
3. `adb pull` clips → train (§4) → export `.onnx`.
4. Bundle the personalized head (update `WakeModelManifest` sha256), set
   `DEFAULT_THRESHOLD` from the validation score distribution.
5. Rebuild with `-PportalOwwWake=true`, install, test on-device: owner fires
   reliably across the room; passive room audio does not false-trigger.
