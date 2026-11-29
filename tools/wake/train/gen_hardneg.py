#!/usr/bin/env python3
"""Dense, SHORT, ACCENT-MATCHED hard negatives: the phrases nearest to "Hey Jarvis" /
"Jarvis" (other "Hey <name>" wakes and -arvis/-ervis rhymes), spoken mostly by the
en_IN voices (Rishi/Aman/Tara) so the model learns to reject the owner's accented
near-misses — the exact failure (Hey Siri/Travis scoring ~0.95).

usage: gen_hardneg.py <out_dir>   -> writes <out_dir>/hardneg_synth/*.wav
"""
import sys, os, subprocess, tempfile

# en_IN first and repeated (accent match is the whole point), then a few others for breadth.
VOICES = ["Rishi", "Aman", "Tara", "Rishi", "Aman", "Tara",
          "Samantha", "Daniel", "Karen", "Moira", "Veena"]
RATES = [150, 175, 200]

PHRASES = [
    "Hey Siri", "Hey Alexa", "Hey Google", "Hey Travis", "Hey Harvey", "Hey Charlie",
    "Hey Marcus", "Hey Service", "Hey David", "Hey Jarred",
    "Travis", "Harvey", "Marcus", "Harvard", "harvest", "service", "nervous",
    "marvelous", "jarred", "Charice", "Clarice", "Davis", "garages", "carpets",
    "service please", "nervous today", "Harvey is here", "Travis called",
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


def main():
    if len(sys.argv) < 2:
        print(__doc__); sys.exit(2)
    d = os.path.join(sys.argv[1], "hardneg_synth"); os.makedirs(d, exist_ok=True)
    n = 0
    for vi, v in enumerate(VOICES):
        for pi, text in enumerate(PHRASES):
            rate = RATES[(vi + pi) % len(RATES)]
            if synth(text, v, rate, os.path.join(d, f"hn_{vi:02d}_{pi:02d}_{rate}.wav")):
                n += 1
    print(f"hardneg_synth: {n} clips -> {d}")


if __name__ == "__main__":
    main()
