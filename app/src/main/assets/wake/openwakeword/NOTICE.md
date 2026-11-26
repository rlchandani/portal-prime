# openWakeWord "Hey Jarvis" models — source & license

These three ONNX files are the pre-trained **openWakeWord** wake-word pipeline, used by
`OpenWakeWordWake` to detect "Hey Jarvis" fully on-device (no network, no API key).

| File | Role | Exporter |
|---|---|---|
| `melspectrogram.onnx` | Stage 1 — 16 kHz PCM → log-mel spectrogram | (pytorch) |
| `embedding_model.onnx` | Stage 2 — Google `speech_embedding` (mel window → 96-d embedding) | (tf2onnx) |
| `hey_jarvis_v0.1.onnx` | Stage 3 — "hey jarvis" classifier (16 embeddings → score) | (pytorch) |

## Source

openWakeWord by David Scripka — https://github.com/dscripka/openWakeWord
Downloaded from release **v0.5.1**:
`https://github.com/dscripka/openWakeWord/releases/download/v0.5.1/<file>`

SHA-256 (as bundled):
- `melspectrogram.onnx`    ba2b0e0f8b7b875369a2c89cb13360ff53bac436f2895cced9f479fa65eb176f
- `embedding_model.onnx`   70d164290c1d095d1d4ee149bc5e00543250a7316b59f31d056cff7bd3075c1f
- `hey_jarvis_v0.1.onnx`   94a13cfe60075b132f6a472e7e462e8123ee70861bc3fb58434a73712ee0d2cb

## License

- openWakeWord **code** is Apache-2.0.
- The pre-trained **model weights** (these files) are licensed **CC BY-NC-SA 4.0**
  (Creative Commons Attribution-NonCommercial-ShareAlike 4.0 International):
  https://creativecommons.org/licenses/by-nc-sa/4.0/

Attribution: openWakeWord, David Scripka (https://github.com/dscripka/openWakeWord).

The NonCommercial term is why these ship behind an OFF-by-default flag: this is a personal /
household fleet (non-commercial use), which is within the CC BY-NC-SA 4.0 grant. Do not
redistribute these weights in a commercial product without the author's permission.
