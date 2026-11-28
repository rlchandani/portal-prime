#!/usr/bin/env python3
"""Score clips through the shared front-end + a classifier head (stock or trained).
Reports the peak score per clip (max over sliding 16-emb windows) and a summary.

usage: score.py <model_dir> <head.onnx> <wav_or_glob> [...]
  model_dir : dir with melspectrogram.onnx + embedding_model.onnx
  head.onnx : classifier, [1,16,96] -> [1,1] (e.g. the stock hey_jarvis_v0.1.onnx)
"""
import sys, glob, os
import numpy as np
import onnxruntime as ort
from frontend import Frontend, load_wav_int16, feature_windows


def peak_score(fe, head, head_in, audio):
    wins = feature_windows(fe.clip_embeddings(audio))
    best = 0.0
    for w in wins:
        s = float(head.run(None, {head_in: w[None].astype(np.float32)})[0].reshape(-1)[0])
        best = max(best, s)
    return best


def main():
    if len(sys.argv) < 4:
        print(__doc__); sys.exit(2)
    fe = Frontend(sys.argv[1])
    so = ort.SessionOptions(); so.intra_op_num_threads = 1
    head = ort.InferenceSession(sys.argv[2], so)
    head_in = head.get_inputs()[0].name
    paths = []
    for a in sys.argv[3:]:
        paths += sorted(glob.glob(a)) if any(c in a for c in "*?[") else [a]
    peaks = []
    for p in paths:
        try:
            pk = peak_score(fe, head, head_in, load_wav_int16(p))
            peaks.append(pk)
            print(f"{pk:7.4f}  {os.path.basename(p)}")
        except Exception as e:
            print(f"  ERR   {os.path.basename(p)}: {e}")
    if peaks:
        a = np.array(peaks)
        print(f"\nclips={len(a)}  min={a.min():.4f}  med={np.median(a):.4f}  max={a.max():.4f}")


if __name__ == "__main__":
    main()
