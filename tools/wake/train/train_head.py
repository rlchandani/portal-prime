#!/usr/bin/env python3
"""Train a personalized openWakeWord classifier head and export it as a drop-in
replacement for hey_jarvis_v0.1.onnx ([1,16,96] -> [1,1], Sigmoid baked in, opset 13).

Features are computed with the SHARED, device-faithful front-end (frontend.py), so the
trained head is guaranteed compatible with the Android runtime — no runtime changes.

Head architecture is exactly openWakeWord's upstream `Net`/`FCNBlock` (verified against
dscripka/openWakeWord train.py); hidden width is free as long as I/O stays [1,16,96]->[1,1].

Run isolated to avoid the local-module shadowing hazard: python3 -I train_head.py ...
"""
import argparse, glob, os, random
import numpy as np
import onnx
import torch
import torch.nn as nn
from frontend import Frontend, load_wav_int16, feature_windows, EMBEDDING_DIM, FEATURE_WINDOW, SAMPLE_RATE


# ---------------- head (exact upstream openWakeWord geometry) ----------------
class FCNBlock(nn.Module):
    def __init__(self, d):
        super().__init__()
        self.fcn_layer = nn.Linear(d, d); self.layer_norm = nn.LayerNorm(d); self.relu = nn.ReLU()
    def forward(self, x):
        return self.relu(self.layer_norm(self.fcn_layer(x)))


class Net(nn.Module):
    def __init__(self, shape=(FEATURE_WINDOW, EMBEDDING_DIM), d=64, n_blocks=1):
        super().__init__()
        self.flatten = nn.Flatten()
        self.layer1 = nn.Linear(shape[0] * shape[1], d); self.layernorm1 = nn.LayerNorm(d); self.relu1 = nn.ReLU()
        self.blocks = nn.ModuleList([FCNBlock(d) for _ in range(n_blocks)])
        self.last_layer = nn.Linear(d, 1); self.last_act = nn.Sigmoid()
    def forward(self, x):
        x = self.relu1(self.layernorm1(self.layer1(self.flatten(x))))
        for b in self.blocks:
            x = b(x)
        return self.last_act(self.last_layer(x))


# ---------------- data ----------------
def expand(globs):
    out = []
    for g in globs:
        out += sorted(glob.glob(g)) if any(c in g for c in "*?[") else [g]
    return out


def augment(x, noises, rng):
    """Cheap, dependency-light far-field robustness: gain + background-noise mix."""
    clips = [x]
    for g in (0.5, 1.6):
        clips.append(np.clip(x * g, -32768, 32767))
    for snr_db in (15, 6):
        if noises:
            n = noises[rng.randrange(len(noises))]
            n = np.resize(n, len(x)) if len(n) else np.zeros_like(x)
            scale = (np.std(x) / (np.std(n) + 1e-6)) * (10 ** (-snr_db / 20.0))
            clips.append(np.clip(x + n * scale, -32768, 32767))
    return clips


def clip_window_set(fe, paths, label, pad_s, augment_on, noises, rng):
    """Return (windows, labels, per-clip index) — split happens by clip, not window."""
    wins, labs, clip_of = [], [], []
    target = int(pad_s * SAMPLE_RATE)
    for ci, p in enumerate(paths):
        x = load_wav_int16(p)
        if len(x) < target:
            x = np.pad(x, (0, target - len(x)))
        variants = augment(x, noises, rng) if augment_on else [x]
        for v in variants:
            for w in feature_windows(fe.clip_embeddings(v)):
                wins.append(w); labs.append(label); clip_of.append(p)
    return wins, labs, clip_of


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--frontend", required=True, help="dir with melspectrogram.onnx + embedding_model.onnx")
    ap.add_argument("--pos", nargs="+", required=True)
    ap.add_argument("--neg", nargs="+", required=True)
    ap.add_argument("--background", nargs="*", default=[], help="noise wavs for augmentation")
    ap.add_argument("--out", required=True)
    ap.add_argument("--dim", type=int, default=64)
    ap.add_argument("--epochs", type=int, default=120)
    ap.add_argument("--val-frac", type=float, default=0.2)
    ap.add_argument("--pos-weight", type=float, default=1.0, dest="pos_weight")
    ap.add_argument("--weight-decay", type=float, default=1e-3, dest="weight_decay")
    ap.add_argument("--pad-s", type=float, default=2.5)
    ap.add_argument("--seed", type=int, default=0)
    a = ap.parse_args()

    rng = random.Random(a.seed); torch.manual_seed(a.seed); np.random.seed(a.seed)
    fe = Frontend(a.frontend)
    noises = [load_wav_int16(p) for p in expand(a.background)]

    pos_paths = expand(a.pos); neg_paths = expand(a.neg)
    rng.shuffle(pos_paths); rng.shuffle(neg_paths)
    # split by CLIP to avoid window leakage across train/val
    def split(paths):
        k = max(1, int(len(paths) * a.val_frac))
        return paths[k:], paths[:k]
    pos_tr, pos_val = split(pos_paths); neg_tr, neg_val = split(neg_paths)
    print(f"clips: pos {len(pos_tr)}tr/{len(pos_val)}val  neg {len(neg_tr)}tr/{len(neg_val)}val  noises={len(noises)}")

    Xp, yp, _ = clip_window_set(fe, pos_tr, 1, a.pad_s, True, noises, rng)
    Xn, yn, _ = clip_window_set(fe, neg_tr, 0, a.pad_s, True, noises, rng)
    X = np.stack(Xp + Xn).astype(np.float32); y = np.array(yp + yn, dtype=np.float32)
    print(f"train windows: pos {len(Xp)}  neg {len(Xn)}")

    net = Net(d=a.dim); opt = torch.optim.Adam(net.parameters(), 1e-3, weight_decay=a.weight_decay)
    # Positive-class weight. 1.0 = balanced (treat a false positive as costly as a false negative). Weighting
    # positives UP (e.g. the neg/pos ratio) wrecks precision — it pushes the model to call everything a wake.
    # We WANT precision (no false triggers on TV/room), so default to 1.0 and let the larger negative set teach it.
    pos_w = torch.tensor([a.pos_weight])
    lossf = nn.BCEWithLogitsLoss(pos_weight=pos_w)  # apply to pre-sigmoid logits
    Xt = torch.tensor(X); yt = torch.tensor(y)[:, None]

    # train on logits: temporarily read the layer before Sigmoid
    def logits(m, xb):
        h = m.relu1(m.layernorm1(m.layer1(m.flatten(xb))))
        for b in m.blocks:
            h = b(h)
        return m.last_layer(h)

    net.train()
    for ep in range(a.epochs):
        opt.zero_grad(); out = logits(net, Xt); loss = lossf(out, yt); loss.backward(); opt.step()
        if (ep + 1) % 30 == 0:
            print(f"  ep{ep+1:3d} loss {loss.item():.4f}")
    net.eval()

    # Export [1,16,96] -> [1,1], Sigmoid baked in, to match the device-proven stock head
    # EXACTLY: ir_version=7, opset=13, LayerNorm DECOMPOSED into primitives (the fused
    # LayerNormalization op only exists at opset>=17 and the Android onnxruntime that loads
    # the stock opset-13 models may not support it). dynamo=False forces the legacy
    # TorchScript exporter, which decomposes nn.LayerNorm.
    torch.onnx.export(net, torch.rand(1, FEATURE_WINDOW, EMBEDDING_DIM), a.out,
                      opset_version=13, do_constant_folding=True, dynamo=False,
                      input_names=["x.1"], output_names=["score"])
    _m = onnx.load(a.out)
    if _m.ir_version > 7:           # pin ir_version to the stock models' value
        _m.ir_version = 7; onnx.save(_m, a.out)
    ops = sorted({n.op_type for n in _m.graph.node})
    assert "LayerNormalization" not in ops, f"fused LayerNorm leaked into {a.out}: {ops}"
    print(f"exported {a.out}  ir={_m.ir_version} ops={ops}")

    # quick in-process val (clip-level peak) for a sanity read; score.py is the airtight check
    import onnxruntime as ort
    so = ort.SessionOptions(); so.intra_op_num_threads = 1
    head = ort.InferenceSession(a.out, so); hin = head.get_inputs()[0].name
    def peak(path):
        wins = feature_windows(fe.clip_embeddings(np.pad(load_wav_int16(path),
                               (0, max(0, int(a.pad_s * SAMPLE_RATE) - len(load_wav_int16(path)))))))
        return max((float(head.run(None, {hin: w[None].astype(np.float32)})[0].reshape(-1)[0]) for w in wins), default=0.0)
    pv = [peak(p) for p in pos_val]; nv = [peak(p) for p in neg_val]
    print(f"VAL pos peak min/med/max: {np.min(pv):.3f}/{np.median(pv):.3f}/{np.max(pv):.3f}")
    print(f"VAL neg peak max (FP risk): {np.max(nv):.3f}")
    print(f"VAL pass@0.40 pos: {np.mean(np.array(pv) > 0.40):.2f}   neg>0.40: {np.mean(np.array(nv) > 0.40):.2f}")


if __name__ == "__main__":
    main()
