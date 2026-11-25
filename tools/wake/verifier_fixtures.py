#!/usr/bin/env python3
# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.
"""
Golden-fixture generator for the on-device stage-2 wake VERIFIER feature pipeline.

Mirrors tools/wake/microfrontend_vectors.py: it emits the reference output of a
reference implementation (here, librosa) for a set of *synthetic, deterministic*
signals, so the pure-Kotlin on-device port (FloatFft / VerifierMel / VerifierFeatures)
can be checked against it bit-closely in a JVM unit test — with NO recorded audio
and nothing owner-specific committed.

The feature pipeline reproduced here is EXACTLY the one in the offline trainer
(wake-train/verifier/train_verifier.py, feat_window): over a ~1.5 s / 16 kHz window,
  RMS-normalize to 0.1
  -> librosa.melspectrogram(n_fft=400, hop=160, n_mels=40, power=2.0)   (Slaney mel, periodic Hann,
                                                                         center=True, zero / 'constant' pad)
  -> power_to_db(top_db=80)
  -> mfcc(n_mfcc=13, DCT-II ortho)
  -> spectral_centroid / spectral_rolloff(0.85) / zero_crossing_rate   (n_fft/frame_length=2048)
  -> aggregate to a 109-dim vector [logmel.mean, logmel.std, mfcc.mean, mfcc.std, centroid, rolloff, zcr]
The vector emitted is POST-RMS-norm, PRE-standardize — the same vector the scaler in
the verifier JSON consumes. Scoring (standardize + logistic sigmoid) is covered
separately by a self-contained synthetic model in WakeVerifierTest, so these golden
vectors never go stale when the owner retrains.

The integer signal generator is identical to the one mirrored in Kotlin
(VerifierFeaturesTest.signal / MicroFrontendTest.signal): an LCG plus a stepped
triangle wave, so Python and Kotlin start from bit-identical int16 input.

Usage:
  python3 verifier_fixtures.py [--out <path>]
Requires: numpy, librosa (only to GENERATE; the committed JSON needs neither).
"""
import argparse
import json
import os

import numpy as np
import librosa

SR = 16000
WIN = 24000           # 1.5 s
N_FFT = 400
HOP = 160
N_MELS = 40
N_MFCC = 13
TARGET_RMS = 0.1


def signal(count, seed):
    """Integer-only generator, bit-identical to the Kotlin mirror."""
    state = seed & 0xFFFFFFFF
    out = np.empty(count, dtype=np.int32)
    for n in range(count):
        state = (state * 1664525 + 1013904223) & 0xFFFFFFFF
        noise = (state >> 16) - 32768
        period = 18 + (n // 800) % 70
        phase = n % period
        if phase < period // 2:
            tri = (4 * 8000 * phase) // period - 16000
        else:
            tri = 16000 - (4 * 8000 * (phase - period // 2)) // period
        sel = (n // 4000) % 6
        if sel == 0:
            s = 0
        elif sel == 1:
            s = noise >> 6
        elif sel == 2:
            s = tri + (noise >> 4)
        elif sel == 3:
            s = 3 * tri + (noise >> 2)
        elif sel == 4:
            s = (tri >> 3) + (noise >> 9)
        else:
            s = noise
        out[n] = max(-32768, min(32767, s))
    return out


def rms_normalize(y):
    r = np.sqrt(np.mean(y ** 2)) + 1e-9
    return (y * (TARGET_RMS / r)).astype(y.dtype)


def feat_window(w):
    """Byte-for-byte the trainer's feat_window (wake-train/verifier/train_verifier.py)."""
    w = rms_normalize(w)
    mel = librosa.feature.melspectrogram(y=w, sr=SR, n_fft=N_FFT, hop_length=HOP,
                                         n_mels=N_MELS, power=2.0)
    logmel = librosa.power_to_db(mel + 1e-10)
    mfcc = librosa.feature.mfcc(S=logmel, n_mfcc=N_MFCC)
    cent = librosa.feature.spectral_centroid(y=w, sr=SR, hop_length=HOP)
    roll = librosa.feature.spectral_rolloff(y=w, sr=SR, hop_length=HOP)
    zcr = librosa.feature.zero_crossing_rate(w, hop_length=HOP)
    parts = [
        logmel.mean(1), logmel.std(1),
        mfcc.mean(1), mfcc.std(1),
        [cent.mean(), roll.mean(), zcr.mean()],
    ]
    return np.concatenate([np.ravel(p) for p in parts]).astype("float64")


def main():
    ap = argparse.ArgumentParser()
    default_out = os.path.join(os.path.dirname(__file__), "..", "..", "app", "src",
                               "test", "resources", "wake", "verifier-fixtures.json")
    ap.add_argument("--out", default=os.path.normpath(default_out))
    a = ap.parse_args()

    seeds = [12345, 99, 2027, 65537]
    fixtures = []
    for seed in seeds:
        w = signal(WIN, seed).astype(np.float32) / 32768.0
        feat = feat_window(w)
        fixtures.append({
            "name": f"synthetic-seed-{seed}",
            "seed": seed,
            "length": WIN,
            "features": [float(x) for x in feat],
        })

    doc = {
        "meta": {
            "kind": "wake_stage2_verifier_feature_golden",
            "sr": SR, "win": WIN, "n_fft": N_FFT, "hop": HOP,
            "n_mels": N_MELS, "n_mfcc": N_MFCC, "target_rms": TARGET_RMS,
            "dim": 109,
            "layout": "logmel_mean(40),logmel_std(40),mfcc_mean(13),mfcc_std(13),"
                      "[centroid,rolloff,zcr]",
            "note": "POST-rms-norm, PRE-standardize 109-dim vectors from the librosa "
                    "reference pipeline for deterministic synthetic signals. "
                    "Regenerate with tools/wake/verifier_fixtures.py.",
        },
        "fixtures": fixtures,
    }
    os.makedirs(os.path.dirname(a.out), exist_ok=True)
    with open(a.out, "w") as f:
        json.dump(doc, f, indent=2)
    print(f"wrote {a.out} ({len(fixtures)} fixtures, dim={len(fixtures[0]['features'])})")


if __name__ == "__main__":
    main()
