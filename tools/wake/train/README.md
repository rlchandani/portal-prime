# Personalized "Hey Jarvis" wake-word training

Trains a per-speaker openWakeWord **classifier head** that drops into the Android
runtime (`OpenWakeWordWake.kt`) with **no runtime code changes**. See the design in
[`docs/plans/jarvis-wake-training.md`](../../../docs/plans/jarvis-wake-training.md).

## Why only the head

The runtime is three frozen ONNX stages: `melspectrogram` → `embedding_model` →
`hey_jarvis_v0.1` (classifier). Stages 1–2 are generic and shared; **only the
classifier head is wake-word/speaker specific.** Personalization retrains just that
head on embeddings computed with the *exact* device front-end, so the result is a
drop-in `.onnx` with signature `[1,16,96] → [1,1]` (Sigmoid baked in).

## Files

| file | role |
|---|---|
| `frontend.py` | **Shared, device-faithful front-end** (÷32768 → mel → `x/10+2` → 76-frame window → 96-d embedding → 16-emb windows, with the device's zero-seeded feature buffer). Single source of truth for train/inference parity. |
| `gen_synth.py` | Generate synthetic positives/hard-negatives across macOS `say` voices incl. `en_IN` (Rishi/Aman/Tara). Pipeline proof + phonetic coverage the ~50 real clips can't span. |
| `train_head.py` | Compute embeddings, train the head (upstream `Net`/`FCNBlock` geometry), export ONNX **ir=7 / opset=13 / LayerNorm decomposed** (matches the stock head so the device onnxruntime can load it). |
| `score.py` | Score clips through the shared front-end + any head (stock or trained). The airtight validation gate. |

## Setup

```bash
python3 -m venv venv && ./venv/bin/pip install onnx onnxruntime numpy torch soundfile scipy onnxscript
```

## Workflow

```bash
M=../../../app/src/main/assets/wake/openwakeword   # the three frozen ONNX stages

# 0. (sanity) stock head scores a clean synthetic "Hey Jarvis" ~0.99, a non-wake ~0.0
./venv/bin/python score.py $M $M/hey_jarvis_v0.1.onnx pos/*.wav

# 1. owner records via Settings › Jarvis › "Teach Jarvis your voice"; pull the clips
adb pull /sdcard/Android/data/com.immortal.launcher.debug/files/wake-capture/ data/

# 2. synthetic coverage (optional but recommended for phonetic breadth)
./venv/bin/python gen_synth.py data

# 3. train (real positives in-training, hold out some; negatives = room + near-miss + generic)
./venv/bin/python train_head.py --frontend $M \
    --pos "data/pos_real/*.wav" "data/pos_synth/*.wav" \
    --neg "data/neg_real/*.wav" "data/neg_synth/*.wav" "data/generic_neg/*.wav" \
    --background data/room/*.wav --out hey_jarvis_custom.onnx

# 4. validate on HELD-OUT real clips vs stock (must beat ~0.14 and keep neg max < threshold)
./venv/bin/python score.py $M hey_jarvis_custom.onnx data/val_pos/*.wav
./venv/bin/python score.py $M hey_jarvis_custom.onnx data/val_neg/*.wav

# 5. bundle: replace app/.../assets/wake/openwakeword/hey_jarvis_v0.1.onnx,
#    update WakeModelManifest sha256, set DEFAULT_THRESHOLD between neg-max and pos-median.
```

## Proven so far (synthetic, 2026-11-28)

- Pipeline runs end-to-end; exported head is device-compatible (ir=7/opset=13,
  decomposed LayerNorm, verified `assert` in `train_head.py`).
- Stock head scores **Indian-accented** synthetic "Hey Jarvis"/"Jarvis" at median
  **~0.20** (corroborates the owner's real 0.14 — an accent gap, not a bug); a head
  trained on accent-matched data lifts the same positives to median **~0.96**.

## Open before shipping a real model

- **False positives.** The synthetic proof fired on ~46% of *adversarial hard
  negatives* (bare "Jarvis", "Harvest", "Service"…) with a tiny toy negative set.
  The real run needs a proper negative corpus (the owner's 60 s room + near-misses
  **plus** a few hours of generic speech/music/noise) and must report held-out
  `neg max < threshold` before bundling. Do not ship on positive recall alone.
- Validation must be on the owner's **held-out real** voice, not train-set recall.
