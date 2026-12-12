#!/usr/bin/env python3
# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.
"""
Python mirror of the ON-DEVICE speaker enrollment (SpeakerEnroll.kt / SpeakerAugment.kt / SpeakerProfiles.kt).

Every function here is the reference the Kotlin port is golden-tested against (speaker_augment_fixtures.py ->
SpeakerAugmentTest) and the pipeline the acceptance test (check_ondevice_enrollment.py) runs on the owner's takes.
Keep the two in lock-step: a change here without the same change in Kotlin breaks SpeakerAugmentTest.

Pipeline for one "Hey Jarvis" take (raw 16 kHz mono int16 from VOICE_RECOGNITION, the wake engine's own source):
  1. stage 1: the bundled livekit hey_jarvis model streamed over the take in 80 ms steps from its warmed-up state
     (LiveKitScorer.kt: zero state + 25 silent warm-up steps). Peak = first argmax step.
  2. reject the take if the peak < STAGE1_MIN_PEAK ("didn't hear Hey Jarvis") or the window RMS < SILENT_DBFS.
  3. window = take[max(0, end - 24000) : end], end = the peak step's last sample: the 1.5 s ending at stage 1's
     peak, exactly the window the live engine scores (OpenWakeWordWake peakWindow, spk.py windows_for).
  4. padded enrollment, as spk.py / PREREG "asnorm_aug": each take as clean + snr10 + far10. The prototype drew a
     random DiPCo U02 background window; on device the background is the bundled public DiPCo U02 excerpt
     (assets/wake/speaker/noise-v1.pcm, CDLA-Permissive-1.0), take k using windows 2k (snr10) and 2k+1 (far10). The
     far10 room is the prototype's synthetic exponential-decay RIR (build_segments.py `rir`, RT60 U(0.25, 0.7) s,
     DRR U(-3, 6) dB) drawn from a SplitMix64 stream seeded AUG_SEED + k, so Kotlin and Python draw identical RIRs.
     SNR is set against the active (non-silent) speech RMS as in build_segments.py `degrade`; the mix keeps the
     window's length, and is peak-limited to 0.99.
  5. embed the 15 windows (WeSpeaker ResNet34 + training-matched Kaldi fbank), store raw; the scorer L2-normalises.
  6. implicit enrollment pads each adopted wake window the same way (slot 5 + n). Measured on the owner's data:
     adopting 9 clean owner wakes UN-padded raised household near-miss accepts 36 -> 49 of 1,306 (several at
     child/female pitch); padded, 36 -> 34 (prototype 29). See check_ondevice_enrollment.py section E.
"""
import math

import numpy as np

SR = 16000
WINDOW = 24000            # 1.5 s, SpeakerVerifier.WINDOW_SAMPLES
STEP = 1280               # 80 ms, LiveKitScorer.FRAME_SAMPLES
WARMUP_STEPS = 25         # LiveKitScorer.WARMUP_FRAMES
STAGE1_MIN_PEAK = 0.30    # SpeakerEnroll.STAGE1_MIN_PEAK
SILENT_DBFS = -60.0       # SpeakerEnroll.SILENT_DBFS: window RMS below this = a silent take
SNR_DB = 10.0
AUG_SEED = 20261212       # SpeakerAugment.SEED
FRAME = 400               # build_segments.py FRAME (25 ms) for the active-RMS measure
PEAK_LIMIT = 0.99
THRESHOLD = 2.78695806971271   # PREREG speaker_check threshold (frozen)
TOP_N = 100
NOISE_WINDOWS = 10        # two per take
TAKES = 5

MASK = (1 << 64) - 1


class SplitMix64:
    """SplitMix64 (Steele, Lea & Flood 2014) -- tiny, exactly reproducible in Kotlin (SpeakerAugment.Rng)."""

    def __init__(self, seed):
        self.state = seed & MASK

    def next_u64(self):
        self.state = (self.state + 0x9E3779B97F4A7C15) & MASK
        z = self.state
        z = ((z ^ (z >> 30)) * 0xBF58476D1CE4E5B9) & MASK
        z = ((z ^ (z >> 27)) * 0x94D049BB133111EB) & MASK
        return z ^ (z >> 31)

    def uniform(self):
        """[0, 1) with 53 random bits."""
        return (self.next_u64() >> 11) * (1.0 / (1 << 53))

    def normal(self):
        """Box-Muller, one normal per two uniforms (the cosine branch only)."""
        u1 = self.uniform()
        u2 = self.uniform()
        return math.sqrt(-2.0 * math.log(1.0 - u1)) * math.cos(2.0 * math.pi * u2)


def rir(rng):
    """build_segments.py `rir` with this module's RNG: exponential-decay noise tail, direct path at 0 dB + DRR."""
    rt60 = 0.25 + 0.45 * rng.uniform()
    drr_db = -3.0 + 9.0 * rng.uniform()
    n = int(SR * rt60 * 1.2)
    tail = np.empty(n, dtype=np.float64)
    for i in range(n):
        tail[i] = rng.normal() * math.exp(-6.9 * (i / SR) / rt60)
    tail[: int(0.003 * SR)] = 0.0
    tail /= math.sqrt(float((tail ** 2).sum()))
    h = tail * 10 ** (-drr_db / 20)
    h[0] += 1.0
    return h


def active_rms(x):
    """build_segments.py `active_rms`: RMS over 25 ms frames within 30 dB of the loudest frame."""
    x = np.asarray(x, dtype=np.float64)
    n = len(x) // FRAME * FRAME
    if n == 0:
        return math.sqrt(float((x ** 2).mean()) + 1e-12)
    e = (x[:n].reshape(-1, FRAME) ** 2).mean(1) + 1e-12
    return math.sqrt(float(e[e > e.max() * 1e-3].mean()))


def rms(x):
    x = np.asarray(x, dtype=np.float64)
    return math.sqrt(float((x ** 2).mean()))


def mix_at_snr(speech, noise, snr_db=SNR_DB):
    """build_segments.py `degrade` mixing: speech scaled so its active RMS sits snr_db above the noise RMS."""
    y = np.asarray(speech, dtype=np.float64)
    nz = np.asarray(noise, dtype=np.float64)[: len(y)]
    y = y * (rms(nz) * 10 ** (snr_db / 20) / active_rms(y))
    mix = nz + y
    peak = float(np.abs(mix).max())
    return mix * (PEAK_LIMIT / peak) if peak > PEAK_LIMIT else mix


def reverb(x, h):
    """Causal convolution truncated to the window (the tail past the stage-1 peak is never in the scored window)."""
    return np.convolve(np.asarray(x, dtype=np.float64), h)[: len(x)]


def augment(window, slot, noise_windows):
    """(clean, snr10, far10) float32 copies of one 1.5 s window. Slot 0..4 = the explicit takes; an implicit wake
    uses slot 5 + its running count. The slot seeds the RIR (AUG_SEED + slot) and picks noise windows 2j, 2j + 1
    (j = slot mod 5), so every copy is reproducible from the window and the slot alone."""
    x = np.asarray(window, dtype=np.float32).astype(np.float64)
    rng = SplitMix64(AUG_SEED + slot)
    j = slot % TAKES
    snr = mix_at_snr(x, noise_windows[2 * j])
    far = mix_at_snr(reverb(x, rir(rng)), noise_windows[2 * j + 1])
    return [x.astype(np.float32), snr.astype(np.float32), far.astype(np.float32)]


# ---- stage 1 (mirror of LiveKitScorer.kt) -----------------------------------------------------------------------
class LiveKit:
    def __init__(self, model_path):
        import onnxruntime as ort
        so = ort.SessionOptions()
        so.intra_op_num_threads = 1
        so.inter_op_num_threads = 1
        self.sess = ort.InferenceSession(str(model_path), so, providers=["CPUExecutionProvider"])
        self.states = [i for i in self.sess.get_inputs() if i.name != "chunk"]
        zero = {i.name: np.zeros(i.shape, dtype=np.int64 if "int64" in i.type else np.float32) for i in self.states}
        self.state = zero
        for _ in range(WARMUP_STEPS):
            self.step(np.zeros(STEP, dtype=np.float32))
        self.warm = dict(self.state)

    def reset(self):
        self.state = dict(self.warm)

    def step(self, frame):
        feeds = dict(self.state)
        feeds["chunk"] = np.asarray(frame, dtype=np.float32)[None]
        outs = self.sess.run(None, feeds)
        names = [o.name for o in self.sess.get_outputs()]
        res = dict(zip(names, outs))
        self.state = {i.name: res[i.name + "_out"] for i in self.states}
        return float(res["score"][0])

    def trace(self, take_i16):
        """Scores of every full 80 ms step of the take, from the warmed-up state."""
        self.reset()
        x = np.asarray(take_i16, dtype=np.int16).astype(np.float32) / 32768.0
        return [self.step(x[i * STEP: (i + 1) * STEP]) for i in range(len(x) // STEP)]


def peak_window(take_i16, scores):
    """(window float32 in [-1, 1], peak score, end sample) or a rejection reason string."""
    if not scores:
        return "too-short"
    k = int(np.argmax(scores))
    peak = float(scores[k])
    end = (k + 1) * STEP
    x = np.asarray(take_i16, dtype=np.int16).astype(np.float32) / 32768.0
    w = x[max(0, end - WINDOW): end]
    level = 20 * math.log10(rms(w) + 1e-12)
    if level < SILENT_DBFS:
        return "silent"
    if peak < STAGE1_MIN_PEAK:
        return "not-heard"
    return w, peak, end


# ---- scoring (mirror of SpeakerScore.kt / SpeakerProfiles.kt) ---------------------------------------------------
def unit(m):
    m = np.asarray(m, dtype=np.float64)
    return m / np.linalg.norm(m, axis=-1, keepdims=True)


def top_stats(scores, top_n=TOP_N):
    top = np.sort(scores, axis=-1)[..., -top_n:]
    return top.mean(-1), top.std(-1) + 1e-9


class Profile:
    """One person's scorer: mean cosine vs their rows, AS-norm vs the cohort (spk.py Verifier.score_emb)."""

    def __init__(self, rows, cohort):
        self.En = unit(rows)
        self.C = unit(cohort)
        self.e_mu, self.e_sd = top_stats((self.C @ self.En.T).mean(1))

    def score(self, e):
        e = unit(e)
        s = e @ self.En.T
        s = s.mean(-1)
        t_mu, t_sd = top_stats(e @ self.C.T)
        return 0.5 * ((s - self.e_mu) / self.e_sd + (s - t_mu) / t_sd)


def load_cohort(path, dim=256):
    a = np.fromfile(str(path), dtype="<f4")
    assert a.size % dim == 0, a.size
    return a.reshape(-1, dim)


def load_noise(path):
    a = np.fromfile(str(path), dtype="<i2").astype(np.float32) / 32768.0
    assert a.size == NOISE_WINDOWS * WINDOW, a.size
    return a.reshape(NOISE_WINDOWS, WINDOW)
