#!/usr/bin/env python3
"""Auto-split the continuous 'Teach Jarvis your voice' recordings into individual
training clips. Each long take (the owner repeated the phrase with pauses) is cut at
silence into one clip per utterance, using energy-based VAD. Routes by the sidecar
JSON's kind: WAKE -> positives, NEGATIVE/near-miss -> hard negatives, ROOM -> sliced
background negatives.

usage: segment.py <capture_dir> <out_dir>
  capture_dir : pulled wake-capture/ dir (clip.wav + clip.json sidecars)
  out_dir     : writes pos_real/, neg_real/, room/
"""
import sys, os, glob, json, wave
import numpy as np

SR = 16000
FRAME = 400          # 25 ms
HOP = 160            # 10 ms
MIN_SPEECH_MS = 150  # drop blips shorter than this
MERGE_GAP_MS = 120   # bridge gaps shorter than this within one utterance
PAD_MS = 200         # keep a little air around each utterance
CLIP_MS = 2500       # standard clip length (pad/trim to this)
ROOM_WIN_MS = 2000   # room take -> fixed negative windows


def load(path):
    with wave.open(path, "rb") as w:
        assert w.getframerate() == SR and w.getnchannels() == 1 and w.getsampwidth() == 2, path
        return np.frombuffer(w.readframes(w.getnframes()), dtype="<i2").astype(np.float32)


def save(path, samples):
    pcm = np.clip(np.round(samples), -32768, 32767).astype("<i2")
    with wave.open(path, "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(SR)
        w.writeframes(pcm.tobytes())


def speech_regions(x):
    """Return (start,end) sample ranges of speech via energy VAD with an adaptive floor."""
    n_frames = max(0, 1 + (len(x) - FRAME) // HOP)
    if n_frames == 0:
        return []
    rms = np.array([np.sqrt(np.mean(x[i * HOP:i * HOP + FRAME] ** 2) + 1e-9) for i in range(n_frames)])
    floor, peak = np.percentile(rms, 20), np.percentile(rms, 95)
    thresh = floor + 0.20 * (peak - floor)          # adaptive: 20% up from the noise floor
    voiced = rms > max(thresh, floor * 2.0)
    regions, i = [], 0
    merge_gap = MERGE_GAP_MS // (HOP * 1000 // SR)
    min_len = MIN_SPEECH_MS // (HOP * 1000 // SR)
    while i < len(voiced):
        if not voiced[i]:
            i += 1; continue
        j = i
        while j < len(voiced):
            if voiced[j]:
                j += 1
            else:                                   # peek across a short gap
                k = j
                while k < len(voiced) and not voiced[k] and k - j < merge_gap:
                    k += 1
                if k < len(voiced) and voiced[k] and k - j < merge_gap:
                    j = k
                else:
                    break
        if j - i >= min_len:
            regions.append((i * HOP, min(len(x), j * HOP + FRAME)))
        i = j + 1
    return regions


def standardize(x, seg):
    pad = PAD_MS * SR // 1000
    s = max(0, seg[0] - pad); e = min(len(x), seg[1] + pad)
    clip = x[s:e]
    target = CLIP_MS * SR // 1000
    if len(clip) >= target:
        return clip[:target]
    return np.pad(clip, (0, target - len(clip)))


def main():
    if len(sys.argv) < 3:
        print(__doc__); sys.exit(2)
    cap, out = sys.argv[1], sys.argv[2]
    dirs = {k: os.path.join(out, k) for k in ("pos_real", "neg_real", "room")}
    for d in dirs.values():
        os.makedirs(d, exist_ok=True)
    counts = {k: 0 for k in dirs}
    for wav in sorted(glob.glob(os.path.join(cap, "**", "*.wav"), recursive=True)):
        side = wav[:-4] + ".json"
        kind = "WAKE"
        phrase = "jarvis"
        if os.path.exists(side):
            meta = json.load(open(side))
            kind = str(meta.get("kind", meta.get("type", "WAKE"))).upper()
            phrase = str(meta.get("phrase", "jarvis")).replace(" ", "-").lower() or "jarvis"
        x = load(wav)
        base = os.path.splitext(os.path.basename(wav))[0]
        if "ROOM" in kind:
            win = ROOM_WIN_MS * SR // 1000
            for i in range(0, max(1, len(x) - win + 1), win):
                save(os.path.join(dirs["room"], f"{base}_{i // win:03d}.wav"), x[i:i + win])
                counts["room"] += 1
        else:
            dest = "neg_real" if ("NEG" in kind or "MISS" in kind) else "pos_real"
            for idx, seg in enumerate(speech_regions(x)):
                save(os.path.join(dirs[dest], f"{phrase}_{base}_{idx:03d}.wav"), standardize(x, seg))
                counts[dest] += 1
    print("segmented:", {k: counts[k] for k in counts})


if __name__ == "__main__":
    main()
