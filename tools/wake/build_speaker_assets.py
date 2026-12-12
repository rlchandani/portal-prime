#!/usr/bin/env python3
# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.
"""
Build the two PUBLIC-DATA assets on-device speaker enrollment needs (app/src/main/assets/wake/speaker/):

  cohort-v1.f32   AS-norm cohort: the prototype's exact cohort (spk.py `Verifier.C`: stage-3 `libri_cohort` +
                  `dipco_cohort`, 958 raw float32 ResNet34 w15 embeddings, little-endian, 256 per row, in
                  segments_meta order). Sources: LibriSpeech dev/test (OpenSLR 12, CC BY 4.0) and DiPCo U01 dev
                  sessions (Zenodo 8122551, CDLA-Permissive-1.0). Embeddings only, no audio.
  noise-v1.pcm    Enrollment-padding background: 10 x 1.5 s windows of DiPCo U02 CH1 *eval*-session audio (the
                  prototype's owner backgrounds; no cohort session), int16 little-endian 16 kHz mono, chosen by
                  SplitMix64(NOISE_SEED) with the prototype's `bg_window` rule (window RMS > -55 dBFS).

Refuses anything that is not one of those public sets: no household or owner audio can reach the APK.
Usage (stage-3 research venv): python -I tools/wake/build_speaker_assets.py --research <wake-research>
"""
import argparse
import hashlib
import json
import math
import sys
from pathlib import Path

import numpy as np
import soundfile as sf

sys.path.insert(0, str(Path(__file__).resolve().parent))
from speaker_ondevice import NOISE_WINDOWS, SR, WINDOW, SplitMix64  # noqa: E402

REPO = Path(__file__).resolve().parents[2]
OUT = REPO / "app" / "src" / "main" / "assets" / "wake" / "speaker"
COHORT_SETS = ("libri_cohort", "dipco_cohort")
NOISE_SEED = 20261213
MIN_BG_DBFS = -55.0


def sha256(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def build_cohort(research):
    s3 = research / "stage3" / "work"
    meta = json.load(open(s3 / "segments_meta.json"))
    E = np.load(s3 / "emb_resnet34.npz")["w15"]
    idx = [i for i, m in enumerate(meta) if m["set"] in COHORT_SETS]
    assert all(meta[i]["set"] in COHORT_SETS for i in idx)
    assert all(meta[i]["item"].startswith(("libri_", "dipco_dev_")) for i in idx), "non-public cohort item"
    C = np.ascontiguousarray(E[idx], dtype="<f4")
    assert C.shape == (958, 256), C.shape
    path = OUT / "cohort-v1.f32"
    C.tofile(path)
    return path, len(idx)


def build_noise(research):
    eval_sessions = sorted({p.name.split("_")[2] for p in (research / "bench" / "data" / "neg_dipco").glob("dipco_eval_*.wav")})
    files = [p for p in sorted((research / "bench" / "data" / "bg_dipco_u02").glob("*_U02.CH1.wav"))
             if p.name.split("_")[0] in eval_sessions]
    assert files and all(p.name.split("_")[0] in eval_sessions for p in files)
    rng = SplitMix64(NOISE_SEED)
    out, picks = [], []
    infos = [sf.info(str(p)) for p in files]
    while len(out) < NOISE_WINDOWS:
        fi = int(rng.uniform() * len(files))
        st = int(rng.uniform() * (infos[fi].frames - WINDOW))
        x, sr = sf.read(str(files[fi]), start=st, stop=st + WINDOW, dtype="int16")
        assert sr == SR and x.ndim == 1 and len(x) == WINDOW
        level = 20 * math.log10(math.sqrt(float(((x.astype(np.float64) / 32768.0) ** 2).mean())) + 1e-12)
        if level > MIN_BG_DBFS:
            out.append(x.astype("<i2"))
            picks.append({"file": files[fi].name, "start": st, "dbfs": round(level, 1)})
    path = OUT / "noise-v1.pcm"
    np.concatenate(out).tofile(path)
    return path, picks


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--research", required=True, type=Path)
    a = ap.parse_args()
    research = a.research.resolve()
    OUT.mkdir(parents=True, exist_ok=True)
    cpath, n = build_cohort(research)
    npath, picks = build_noise(research)
    print(f"{cpath.name}: {n} x 256 float32, {cpath.stat().st_size} B, sha256 {sha256(cpath)}")
    print(f"{npath.name}: {len(picks)} x {WINDOW} int16, {npath.stat().st_size} B, sha256 {sha256(npath)}")
    for p in picks:
        print("  ", p)


if __name__ == "__main__":
    main()
