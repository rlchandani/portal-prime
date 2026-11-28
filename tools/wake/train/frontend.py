"""Shared openWakeWord front-end — the SINGLE source of truth for turning a 16 kHz
mono 16-bit clip into the exact 96-d embedding sequence the Android runtime
produces, so training features and inference features are byte-identical.

Mirrors OpenWakeWordWake.kt streaming loop verified against the device:
  normalize sample/32768 -> mel -> x/10+2 -> append per-hop frames ->
  76-frame window (stride implicit via buffer) -> 96-d embedding -> 16-emb window.

Validated empirically: stock head scores synthetic "Hey Jarvis" ~0.99 and a
non-wake phrase ~0.00 through this front-end (positive+negative control).
"""
import wave, os
import numpy as np
import onnxruntime as ort

SAMPLE_RATE = 16000
FRAME_SAMPLES = 1280
MEL_CONTEXT_SAMPLES = 480
SLICE = FRAME_SAMPLES + MEL_CONTEXT_SAMPLES  # 1760
MEL_BINS = 32
MEL_WINDOW_FRAMES = 76
EMBEDDING_DIM = 96
FEATURE_WINDOW = 16
SKIP_INITIAL_PREDICTIONS = 5


def load_wav_int16(path):
    with wave.open(path, "rb") as w:
        assert w.getframerate() == SAMPLE_RATE, f"{path}: {w.getframerate()}Hz != 16k"
        assert w.getnchannels() == 1, f"{path}: not mono"
        assert w.getsampwidth() == 2, f"{path}: not 16-bit"
        raw = w.readframes(w.getnframes())
    return np.frombuffer(raw, dtype="<i2").astype(np.float32)


def write_wav_int16(path, samples_float):
    pcm = np.clip(np.round(samples_float), -32768, 32767).astype("<i2")
    with wave.open(path, "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(SAMPLE_RATE)
        w.writeframes(pcm.tobytes())


class Frontend:
    """Holds the two frozen stages (mel + embedding). The classifier is NOT here —
    callers (inference / training) own the head."""

    def __init__(self, model_dir):
        so = ort.SessionOptions()
        so.intra_op_num_threads = 1
        self.mel = ort.InferenceSession(os.path.join(model_dir, "melspectrogram.onnx"), so)
        self.emb = ort.InferenceSession(os.path.join(model_dir, "embedding_model.onnx"), so)
        self.mel_in = self.mel.get_inputs()[0].name
        self.emb_in = self.emb.get_inputs()[0].name

    def _mel_frames(self, audio_slice):
        norm = (audio_slice / 32768.0).astype(np.float32)[None, :]
        out = self.mel.run(None, {self.mel_in: norm})[0]
        return out.reshape(-1, MEL_BINS) / 10.0 + 2.0

    def _embedding(self, window_76x32):
        x = np.asarray(window_76x32, dtype=np.float32).reshape(1, MEL_WINDOW_FRAMES, MEL_BINS, 1)
        return self.emb.run(None, {self.emb_in: x})[0].reshape(EMBEDDING_DIM)

    def clip_embeddings(self, audio):
        """Stream a whole clip exactly as the device does; return the ordered list of
        96-d embeddings (one per 1280-sample step once buffers fill)."""
        raw = np.zeros(SLICE, dtype=np.float32)
        mel_buf = [np.ones(MEL_BINS, dtype=np.float32) for _ in range(MEL_WINDOW_FRAMES)]
        embs = []
        pos = 0
        while pos + FRAME_SAMPLES <= len(audio):
            frame = audio[pos:pos + FRAME_SAMPLES]
            pos += FRAME_SAMPLES
            raw = np.concatenate([raw[FRAME_SAMPLES:], frame])
            for f in self._mel_frames(raw):
                mel_buf.append(f)
            if len(mel_buf) < MEL_WINDOW_FRAMES:
                continue
            embs.append(self._embedding(mel_buf[-MEL_WINDOW_FRAMES:]))
        return embs


def feature_windows(embs, skip_initial=SKIP_INITIAL_PREDICTIONS):
    """Exactly the windows the classifier sees at each device step. The device seeds
    its feature buffer with FEATURE_WINDOW zero-embeddings, so it starts classifying
    zero-padded windows from the first embedding — short clips (< 16 embeddings) are
    still scored. Replicate that by prepending (FEATURE_WINDOW-1) zero frames."""
    if not embs:
        return []
    pad = [np.zeros(EMBEDDING_DIM, dtype=np.float32)] * (FEATURE_WINDOW - 1)
    seq = pad + list(embs)
    wins = [np.stack(seq[i:i + FEATURE_WINDOW])
            for i in range(0, len(seq) - FEATURE_WINDOW + 1)]
    return wins[skip_initial:] if skip_initial < len(wins) else wins[-1:]
