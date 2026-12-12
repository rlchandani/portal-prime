#!/usr/bin/env python3
# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.
"""
Export the owner's stage-3 speaker enrollment for the on-device SpeakerVerifier, exactly as pre-registered.

The enrollment is taken verbatim from the offline prototype's own verifier (wake-research holdout/scripts/spk.py
`Verifier`, parameters frozen in holdout/PREREG.json "speaker_check"):
  * model     stage3/models/wespeaker_en_voxceleb_resnet34.onnx (sha256 pinned below = the bundled asset)
  * enrollment 5 genuine owner takes (stage3 score.py split #0 for k=5, rng seed 7+5: takes 001/005/011/022/026),
              each as its clean + snr10 + far10 draw-0 copy (15 L2-normalised 1.5 s embeddings, stage3 emb_resnet34 w15)
  * cohort    libri_cohort + dipco_cohort embeddings (L2-normalised, same file), AS-norm top-100
  * threshold 2.78695806971271 (stage3 results_resnet34.json w15 k5_asnorm_aug far10@90)
It then re-scores the prototype's stored embeddings from the exported (rounded) numbers with an independent
re-implementation of the on-device scorer (SpeakerScore.kt) and fails unless every score agrees.

OWNER-SPECIFIC OUTPUT: never write it into the repository, never commit / sync / ship it. Stage it on a Portal by
hand at filesDir/wake/speaker-enrollment.json or getExternalFilesDir("wake")/speaker-enrollment.json.

Usage (the stage-3 research venv: numpy, onnxruntime, kaldi_native_fbank, soundfile):
  <wake-research>/stage3/venv/bin/python -I tools/wake/export_speaker_enrollment.py --research <wake-research> \
      [--out <wake-research>/stage3/export/speaker-enrollment.json]
"""
import argparse
import hashlib
import json
import sys
from pathlib import Path

import numpy as np

FORMAT = "hearthpane.speaker-enrollment"
VERSION = 1
MODEL_FILE = "wespeaker_en_voxceleb_resnet34.onnx"
MODEL_SHA256 = "6928c40c3b5c695352998c261cb6f2250c4e52a991e324c0f63c2e10fe7c31f8"  # = SpeakerEnrollment.MODEL_SHA256
EXPECTED_TAKES = ["001", "005", "011", "022", "026"]
EXPECTED_THRESHOLD = 2.78695806971271
TOP_N = 100
SIG_DIGITS = 9
SCORE_TOLERANCE = 1e-6   # exported-number rescoring vs the prototype's own scores
STATS_TOLERANCE = 1e-6   # = SpeakerEnrollment.STATS_TOLERANCE
REPO = Path(__file__).resolve().parents[2]


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def rounded(m):
    return [[float(f"{v:.{SIG_DIGITS}g}") for v in row] for row in np.asarray(m, dtype=np.float64)]


# --- independent re-implementation of the on-device scorer (SpeakerScore.kt / SpeakerScorer) -------------------
def unit(m):
    m = np.asarray(m, dtype=np.float64)
    return m / np.linalg.norm(m, axis=-1, keepdims=True)


def top_stats(scores, top_n):
    top = np.sort(scores)[-top_n:]
    return float(top.mean()), float(top.std() + 1e-9)


def device_score(probe, en, coh, e_stats, top_n):
    p = unit(probe)
    raw = float(np.mean(en @ p))
    t_mu, t_sd = top_stats(coh @ p, top_n)
    return 0.5 * ((raw - e_stats[0]) / e_stats[1] + (raw - t_mu) / t_sd)


def load_prototype(research):
    sys.path.insert(0, str(research / "holdout" / "scripts"))
    import spk  # noqa: E402  (the pre-registered prototype verifier, imported -- not copied)
    return spk, spk.Verifier()


def check_prereg(spk, v, research):
    pre = json.load(open(research / "holdout" / "PREREG.json"))["speaker_check"]
    assert pre["threshold"] == EXPECTED_THRESHOLD == spk.THR, (pre["threshold"], spk.THR)
    assert pre["model"].endswith(MODEL_FILE), pre["model"]
    assert (spk.K, spk.TOP_N, spk.WIN_S, spk.SEED) == (5, TOP_N, 1.5, 12), (spk.K, spk.TOP_N, spk.WIN_S, spk.SEED)
    takes = [it[-3:] for it in v.enroll]
    assert takes == EXPECTED_TAKES, takes
    assert v.En.shape == (15, 256), v.En.shape
    model = research / "stage3" / "models" / MODEL_FILE
    assert sha256(model) == MODEL_SHA256, "model file differs from the bundled asset"
    return pre, takes


def parity(v, en, coh, e_stats):
    """Re-score every stored embedding the prototype scored (owner held-out + all impostor sets) from the export."""
    idx = [i for i, m in enumerate(v.meta)
           if (m["set"] == "owner_hj" and m["item"] in v.heldout)
           or m["set"] in ("household", "tts_clean", "tts_far", "libri_test", "dipco_test")]
    proto = np.array([v.score_emb(v.E[i]) for i in idx])
    dev = np.array([device_score(v.E[i], en, coh, e_stats, TOP_N) for i in idx])
    diff = float(np.abs(proto - dev).max())
    flips = int(((proto >= EXPECTED_THRESHOLD) != (dev >= EXPECTED_THRESHOLD)).sum())
    return len(idx), diff, flips


def selftest_cases(v):
    """Three stored embeddings with the prototype's own scores: owner clean, owner far10, a household clip."""
    pick = []
    for want in (("owner_hj", "clean"), ("owner_hj", "far10")):
        pick.append(next(i for i, m in enumerate(v.meta)
                         if m["set"] == want[0] and m["cond"] == want[1] and m["item"] in v.heldout))
    pick.append(next(i for i, m in enumerate(v.meta) if m["set"] == "household"))
    return [{"embedding": rounded([v.E[i]])[0], "score": v.score_emb(v.E[i]), "what": v.meta[i]["set"] + ":" +
             v.meta[i].get("cond", "-")} for i in pick]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--research", required=True, type=Path, help="the wake-research directory")
    ap.add_argument("--out", type=Path, help="default: <research>/stage3/export/speaker-enrollment.json")
    a = ap.parse_args()
    research = a.research.resolve()
    out = (a.out or research / "stage3" / "export" / "speaker-enrollment.json").resolve()
    if out == REPO or REPO in out.parents:
        sys.exit(f"refusing to write owner data inside the repository: {out}")

    spk, v = load_prototype(research)
    pre, takes = check_prereg(spk, v, research)
    en_rows, coh_rows = rounded(v.En), rounded(v.C)
    en, coh = unit(en_rows), unit(coh_rows)
    e_stats = top_stats(np.mean(coh @ en.T, axis=1), TOP_N)
    stats_diff = max(abs(e_stats[0] - float(v.e_mu)), abs(e_stats[1] - float(v.e_sd)))
    assert stats_diff <= STATS_TOLERANCE, stats_diff
    n, diff, flips = parity(v, en, coh, e_stats)
    assert diff <= SCORE_TOLERANCE and flips == 0, (diff, flips)

    doc = {
        "format": FORMAT, "version": VERSION, "model_sha256": MODEL_SHA256,
        "dim": int(v.En.shape[1]), "top_n": TOP_N, "threshold": EXPECTED_THRESHOLD,
        "sample_rate": 16000, "window_s": 1.5,
        "frontend": "kaldi fbank 80 bins, 25/10 ms, hamming, x32768, dither 0, snip_edges, CMN (stage3 common.fbank)",
        "enrollment": en_rows, "cohort": coh_rows,
        "enrollment_cohort_mean": float(v.e_mu), "enrollment_cohort_std": float(v.e_sd),
        "selftest": selftest_cases(v),
        "provenance": {"prereg_speaker_check": pre, "enrollment_takes": takes,
                       "enrollment_conditions": ["clean", "snr10", "far10"], "cohort_size": len(coh_rows),
                       "parity": {"rescored": n, "max_abs_score_diff": diff, "decision_flips": flips,
                                  "stats_diff": stats_diff}},
    }
    out.parent.mkdir(parents=True, exist_ok=True)
    with open(out, "w") as f:
        json.dump(doc, f, separators=(",", ":"))
    print(f"wrote {out} ({out.stat().st_size / 1e6:.1f} MB): enrollment {len(en_rows)}x{doc['dim']}, "
          f"cohort {len(coh_rows)}, threshold {EXPECTED_THRESHOLD}, takes {takes}")
    print(f"parity: {n} stored embeddings rescored from the export, max |diff| {diff:.2e}, {flips} decision flips; "
          f"enrollment stats diff {stats_diff:.2e}")


if __name__ == "__main__":
    main()
