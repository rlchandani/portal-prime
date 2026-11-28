#!/usr/bin/env python3
"""Generate synthetic 16 kHz mono "Hey Jarvis"/"Jarvis" positives and hard-negative
phrases across many macOS `say` voices (incl. en_IN Rishi/Aman/Tara for accent
coverage), at varied speech rates. Used to PROVE the training pipeline end-to-end
before the owner records, and to give the trained head phonetic coverage the ~50
real clips can't span alone.

usage: gen_synth.py <out_dir>
  writes <out_dir>/pos_synth/*.wav and <out_dir>/neg_synth/*.wav
"""
import sys, os, subprocess, tempfile

# Varied English voices; en_IN weighted for the owner's accent.
VOICES = [
    "Rishi", "Aman", "Tara",            # en_IN (accent-matched)
    "Rishi", "Aman", "Tara",            # doubled -> more accent coverage
    "Samantha", "Daniel", "Karen", "Moira", "Fred", "Albert", "Ralph",
    "Kathy", "Reed", "Flo", "Sandy", "Grandma", "Junior",
]
RATES = [150, 175, 200]                 # words-per-minute spread

POSITIVES = ["Hey Jarvis", "Jarvis", "hey Jarvis", "Jarvis,"]
# Hard negatives: phonetically near "Jarvis" + everyday Portal chatter.
NEGATIVES = [
    "Hey Travis", "Harvest", "Service", "Nervous", "Marvelous", "Hey there",
    "Hey Series", "Carcass", "Hey Charice", "Jarvis is", "Hey Jarvis is here no",
    "what time is it", "turn on the lights", "play some music", "what's the weather",
    "set a timer", "good morning", "call grandma", "how are you today",
]


def synth(text, voice, rate, out_wav):
    with tempfile.NamedTemporaryFile(suffix=".aiff", delete=False) as tf:
        aiff = tf.name
    try:
        if subprocess.run(["say", "-v", voice, "-r", str(rate), "-o", aiff, text],
                          capture_output=True).returncode != 0:
            return False
        return subprocess.run(["afconvert", "-f", "WAVE", "-d", "LEI16@16000", "-c", "1",
                               aiff, out_wav], capture_output=True).returncode == 0
    finally:
        if os.path.exists(aiff):
            os.remove(aiff)


def gen(out_dir, sub, phrases):
    d = os.path.join(out_dir, sub); os.makedirs(d, exist_ok=True)
    n = 0
    for vi, voice in enumerate(VOICES):
        for pi, text in enumerate(phrases):
            rate = RATES[(vi + pi) % len(RATES)]
            name = f"{sub}_{vi:02d}_{pi:02d}_{rate}.wav"
            if synth(text, voice, rate, os.path.join(d, name)):
                n += 1
    print(f"{sub}: {n} clips -> {d}")
    return n


def main():
    if len(sys.argv) < 2:
        print(__doc__); sys.exit(2)
    out = sys.argv[1]
    gen(out, "pos_synth", POSITIVES)
    gen(out, "neg_synth", NEGATIVES)


if __name__ == "__main__":
    main()
