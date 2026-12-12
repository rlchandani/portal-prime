#!/usr/bin/env python3
# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.
"""
Golden fixture for the on-device enrollment padding (SpeakerAugment.kt) from speaker_ondevice.py, the Python mirror
the acceptance test runs. Synthetic, deterministic input only (an integer LCG mirrored in SpeakerAugmentTest.signal)
plus the bundled public noise asset, so nothing owner-specific is committed.

Usage (numpy): python3 -I tools/wake/speaker_augment_fixtures.py [--out app/src/test/resources/wake/speaker-augment-fixtures.json]
"""
import argparse
import json
import sys
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
sys.path.insert(0, str(HERE))
import speaker_ondevice as D  # noqa: E402

SLOTS = (0, 4, 7)
PROBES = (0, 1, 100, 4000, 12345, 23999)


def signal(n):
    """Integer LCG, loud and quiet 0.25 s blocks; every value exact in float32 (mirrored in Kotlin)."""
    v, out = 12345, np.empty(n, dtype=np.float32)
    for i in range(n):
        v = (1103515245 * v + 12345) % (1 << 31)
        amp = 1.0 if (i // 4000) % 2 == 0 else 0.05
        out[i] = np.float32(((v >> 8) % 2001 - 1000) / 4000.0 * amp)
    return out


def stats(x):
    x = np.asarray(x, dtype=np.float64)
    return {"n": int(len(x)), "sum": float(x.sum()), "sumsq": float((x ** 2).sum()),
            "probes": [float(x[i]) for i in PROBES if i < len(x)]}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", type=Path, default=REPO / "app/src/test/resources/wake/speaker-augment-fixtures.json")
    a = ap.parse_args()
    rng = D.SplitMix64(D.AUG_SEED)
    longs = [rng.next_u64() for _ in range(4)]
    rng = D.SplitMix64(D.AUG_SEED)
    uniforms = [rng.uniform() for _ in range(4)]
    normals = [rng.normal() for _ in range(4)]
    h = D.rir(D.SplitMix64(D.AUG_SEED))
    noise = D.load_noise(REPO / "app/src/main/assets/wake/speaker/noise-v1.pcm")
    x = signal(D.WINDOW)
    doc = {
        "meta": {"seed": D.AUG_SEED, "snr_db": D.SNR_DB, "window": D.WINDOW, "probes": list(PROBES)},
        "splitmix_u64_hex": [f"{v:016x}" for v in longs],
        "uniforms_after_reset": uniforms,
        "normals_after_4_uniforms": normals,
        "rir_seed0": {"n": int(len(h)), "sum": float(h.sum()), "sumsq": float((h ** 2).sum()),
                      "slice_from": 44, "slice": [float(v) for v in h[44:76]]},
        "active_rms_signal": D.active_rms(x),
        "augment": [{"slot": s, "copies": [stats(c) for c in D.augment(x, s, noise)]} for s in SLOTS],
    }
    a.out.parent.mkdir(parents=True, exist_ok=True)
    a.out.write_text(json.dumps(doc, indent=1) + "\n")
    print("wrote", a.out)


if __name__ == "__main__":
    main()
