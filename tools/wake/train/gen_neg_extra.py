#!/usr/bin/env python3
"""Generate a LARGE, varied generic-negative corpus (household/TV-like speech, other
assistant names, questions, commands, phonetic near-misses) across many macOS voices
and rates. These are the generic negatives the owner's 60 s room + near-miss takes
can't span, needed to hold the trained head's false-positive rate down.

usage: gen_neg_extra.py <out_dir>   -> writes <out_dir>/generic_neg/*.wav
"""
import sys, os, subprocess, tempfile

VOICES = ["Rishi", "Aman", "Tara", "Samantha", "Daniel", "Karen", "Moira", "Fred",
          "Albert", "Ralph", "Kathy", "Reed", "Flo", "Sandy", "Grandma", "Junior",
          "Alex", "Victoria", "Tom", "Alice"]
RATES = [140, 170, 200]

# Deliberately diverse: near-misses, assistant names, chatter, questions, commands.
PHRASES = [
    "Hey Travis can you help me", "the harvest was good this year", "thank you for your service",
    "I'm feeling a little nervous", "what a marvelous day", "Hey Siri set a timer",
    "okay Google turn off the lights", "Alexa play some jazz", "carcass of the old car",
    "Jarvis is a character in Iron Man", "let's watch the news tonight",
    "what time is the meeting tomorrow", "can you pass the salt please",
    "the kids are coming home for dinner", "turn up the volume a bit", "it's raining again",
    "did you call the plumber", "I'll be back in an hour", "where did I leave my keys",
    "the game starts at seven", "remind me to buy milk", "how was your day at work",
    "the weather looks nice today", "let me check my calendar", "we should order pizza",
    "the dog needs a walk", "put on some music please", "what's for breakfast",
    "I think the wifi is down", "close the garage door", "good night everyone sleep well",
    "the traffic was terrible today", "can you lower the thermostat", "happy birthday to you",
    "the movie was really long", "I need to charge my phone", "let's go for a drive",
    "the coffee is almost ready", "she said she would call back", "turn on the fan",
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
    d = os.path.join(sys.argv[1], "generic_neg"); os.makedirs(d, exist_ok=True)
    n = 0
    for vi, v in enumerate(VOICES):
        for pi, text in enumerate(PHRASES):
            if (vi + pi) % 2:            # subsample to ~half for breadth without explosion
                continue
            rate = RATES[(vi + pi) % len(RATES)]
            if synth(text, v, rate, os.path.join(d, f"gneg_{vi:02d}_{pi:02d}_{rate}.wav")):
                n += 1
    print(f"generic_neg: {n} clips -> {d}")


if __name__ == "__main__":
    main()
