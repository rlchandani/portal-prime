#!/usr/bin/env python3
# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.
"""
Golden-fixture generator for the on-device stage-3 wake SPEAKER CHECK (SpeakerFbank / SpeakerScore).

Pattern: tools/wake/verifier_fixtures.py. Everything is generated from *synthetic, deterministic* inputs, so the
pure-Kotlin port is checked against the offline prototype with NO recorded audio and nothing owner-specific
committed:

1. speaker-fbank-fixtures.json -- the prototype's training-matched Kaldi fbank (wake-research stage3/scripts/
   common.py `fbank`, reproduced verbatim below) for the WeSpeaker ResNet34 model: waveform x 32768,
   kaldi-native-fbank 80 mel bins, 25 ms / 10 ms frames, hamming window, dither 0, use_energy False, otherwise
   Kaldi defaults (preemph 0.97, remove_dc_offset, snip_edges, 512-point FFT, power spectrum, low_freq 20 Hz,
   high_freq Nyquist, log floor FLT_EPSILON), then CMN (per-utterance mean subtracted). Inputs come from the same
   integer LCG + stepped-triangle generator mirrored bit-identically in Kotlin (SpeakerFbankTest.signal).

2. speaker-score-fixtures.json -- the prototype's scoring (wake-research holdout/scripts/spk.py `Verifier.score_emb`
   and `cohort_stats`, stage3/scripts/common.py `l2n`, reproduced verbatim below): L2-normalised embeddings, mean
   cosine against the (padded) enrollment set, AS-norm against the top-100 cohort scores on both the enrollment
   and the test side, accept iff score >= threshold. Embeddings are seeded random vectors, NOT model outputs.

Usage (needs numpy + kaldi_native_fbank; the stage-3 research venv has both):
  python3 -I tools/wake/speaker_fixtures.py [--out-dir app/src/test/resources/wake]
"""
import argparse
import json
import os

import kaldi_native_fbank as knf
import numpy as np

SR = 16000
SCALE = 32768.0
WINDOW = "hamming"
TOP_N = 100
FIXTURE_THRESHOLD = 2.78695806971271   # the frozen PREREG threshold, reused only so decisions straddle a real value


# ---------------------------------------------------------------------------------------------------------------
# Verbatim from stage3/scripts/common.py (fbank with the ResNet34 spec: scale 32768, hamming) and l2n.
# ---------------------------------------------------------------------------------------------------------------
def fbank(x, scale, window, high_freq=0.0, snip_edges=True):
    """Kaldi fbank (80 bins, 25/10 ms, dither 0) of float waveform x in [-1, 1], scaled by `scale`; CMN applied."""
    opts = knf.FbankOptions()
    opts.frame_opts.samp_freq = SR
    opts.frame_opts.dither = 0.0
    opts.frame_opts.window_type = window
    opts.frame_opts.snip_edges = snip_edges
    opts.mel_opts.num_bins = 80
    opts.mel_opts.high_freq = high_freq
    opts.use_energy = False
    fb = knf.OnlineFbank(opts)
    fb.accept_waveform(SR, (np.asarray(x, dtype=np.float32) * scale).tolist())
    fb.input_finished()
    n = fb.num_frames_ready
    if n == 0:
        raise ValueError(f"segment too short for fbank: {len(x)} samples")
    feats = np.stack([fb.get_frame(i) for i in range(n)]).astype(np.float32)
    return feats - feats.mean(0, keepdims=True)


def l2n(e):
    e = np.asarray(e, dtype=np.float64)
    return e / np.linalg.norm(e, axis=-1, keepdims=True)


# ---------------------------------------------------------------------------------------------------------------
# Verbatim from holdout/scripts/spk.py (cohort_stats, Verifier.__init__ enrollment stats, Verifier.score_emb).
# ---------------------------------------------------------------------------------------------------------------
def cohort_stats(S):
    top = np.sort(S, axis=-1)[..., -TOP_N:]
    return top.mean(-1), top.std(-1) + 1e-9


def enrollment_stats(En, C):
    return cohort_stats((C @ En.T).mean(1))


def score_emb(e, En, C, e_mu, e_sd):
    e = l2n(e)
    s = float((e @ En.T).mean())
    t_mu, t_sd = cohort_stats(e @ C.T)
    return float(0.5 * ((s - e_mu) / e_sd + (s - t_mu) / t_sd)), s, float(t_mu), float(t_sd)


# ---------------------------------------------------------------------------------------------------------------
# Synthetic signal: bit-identical to SpeakerFbankTest.signal / VerifierFeaturesTest.signal.
# ---------------------------------------------------------------------------------------------------------------
def signal(count, seed):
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


def fbank_raw(x, scale, window):
    """The same knf fbank as `fbank` but BEFORE CMN, to pin absolute log-mel values (CMN hides constant offsets)."""
    opts = knf.FbankOptions()
    opts.frame_opts.samp_freq = SR
    opts.frame_opts.dither = 0.0
    opts.frame_opts.window_type = window
    opts.frame_opts.snip_edges = True
    opts.mel_opts.num_bins = 80
    opts.mel_opts.high_freq = 0.0
    opts.use_energy = False
    fb = knf.OnlineFbank(opts)
    fb.accept_waveform(SR, (np.asarray(x, dtype=np.float32) * scale).tolist())
    fb.input_finished()
    return np.stack([fb.get_frame(i) for i in range(fb.num_frames_ready)]).astype(np.float32)


# (seed, length, offset): offset skips into the generator so a window can start inside a block, not on silence.
# with_raw: also pin the pre-CMN values.
FBANK_CASES = [
    (12345, 24000, 0, True),      # 1.5 s window (the device window), starts with a digital-silence block (log floor)
    (99, 24000, 4000, False),     # 1.5 s window starting in the quiet-noise block
    (2027, 24000, 9001, False),   # 1.5 s window starting mid triangle+noise
    (65537, 7919, 17000, False),  # odd length: 47 frames + a 399-sample tail that snip_edges drops
    (4242, 400, 20000, True),     # exactly one frame (the minimum)
]


def fbank_doc():
    fixtures = []
    for seed, length, offset, with_raw in FBANK_CASES:
        pcm = signal(offset + length, seed)[offset:]
        x = pcm.astype(np.float32) / 32768.0
        feats = fbank(x, SCALE, WINDOW)
        fx = {
            "name": f"synthetic-seed-{seed}-off-{offset}-len-{length}",
            "seed": seed, "offset": offset, "length": length,
            "frames": int(feats.shape[0]),
            "feats": [round(float(v), 6) for v in feats.reshape(-1)],
        }
        if with_raw:
            fx["raw"] = [round(float(v), 5) for v in fbank_raw(x, SCALE, WINDOW).reshape(-1)]
        fixtures.append(fx)
    return {
        "meta": {
            "kind": "wake_stage3_speaker_fbank_golden",
            "sr": SR, "scale": SCALE, "window": WINDOW, "num_bins": 80, "frame_length_ms": 25, "frame_shift_ms": 10,
            "dither": 0.0, "snip_edges": True, "cmn": True, "kaldi_native_fbank": getattr(knf, "__version__", "?"),
            "layout": "feats is row-major [frames][80], post-CMN, rounded to 1e-6; raw (some cases) is pre-CMN, 1e-5",
            "note": "Signal = signal(offset + length, seed)[offset:] / 32768. Regenerate with "
                    "tools/wake/speaker_fixtures.py.",
        },
        "fixtures": fixtures,
    }


def unit(rng, dim):
    v = rng.standard_normal(dim)
    return v / np.linalg.norm(v)


def score_doc():
    rng = np.random.default_rng(20261211)
    dim, n_enroll, n_cohort = 32, 15, 160
    speaker = unit(rng, dim)
    # raw (un-normalised, scaled) embeddings: the scorer must L2-normalise them itself
    enroll = np.stack([(speaker + 0.08 * rng.standard_normal(dim)) * rng.uniform(0.5, 30.0) for _ in range(n_enroll)])
    cohort = np.stack([unit(rng, dim) * rng.uniform(0.5, 30.0) for _ in range(n_cohort)])
    probes = {
        "genuine-close": speaker + 0.06 * rng.standard_normal(dim),
        "genuine-far": speaker + 0.2 * rng.standard_normal(dim),
        "impostor-random": rng.standard_normal(dim),
        "cohort-member": cohort[17] * 3.0 + 0.05 * rng.standard_normal(dim),
        "opposite": -speaker + 0.3 * rng.standard_normal(dim),
    }
    En, C = l2n(enroll), l2n(cohort)
    e_mu, e_sd = enrollment_stats(En, C)
    cases = []
    for name, p in probes.items():
        score, raw, t_mu, t_sd = score_emb(p, En, C, float(e_mu), float(e_sd))
        cases.append({"name": name, "embedding": [float(v) for v in p], "raw_mean_cosine": raw,
                      "test_cohort_mean": t_mu, "test_cohort_std": t_sd, "score": score,
                      "accept": bool(score >= FIXTURE_THRESHOLD)})
    return {
        "meta": {
            "kind": "wake_stage3_speaker_score_golden", "dim": dim, "top_n": TOP_N, "std_eps": 1e-9,
            "threshold": FIXTURE_THRESHOLD,
            "note": "Seeded synthetic embeddings (not model outputs). Expected values from the verbatim prototype "
                    "scoring (holdout/scripts/spk.py). Regenerate with tools/wake/speaker_fixtures.py.",
        },
        "enrollment": [[float(v) for v in row] for row in enroll],
        "cohort": [[float(v) for v in row] for row in cohort],
        "enrollment_cohort_mean": float(e_mu), "enrollment_cohort_std": float(e_sd),
        "cases": cases,
    }


def main():
    ap = argparse.ArgumentParser()
    default_out = os.path.join(os.path.dirname(__file__), "..", "..", "app", "src", "test", "resources", "wake")
    ap.add_argument("--out-dir", default=os.path.normpath(default_out))
    a = ap.parse_args()
    os.makedirs(a.out_dir, exist_ok=True)
    for fname, doc in (("speaker-fbank-fixtures.json", fbank_doc()), ("speaker-score-fixtures.json", score_doc())):
        path = os.path.join(a.out_dir, fname)
        with open(path, "w") as f:
            json.dump(doc, f, separators=(",", ":"))
            f.write("\n")
        print(f"wrote {path}")


if __name__ == "__main__":
    main()
