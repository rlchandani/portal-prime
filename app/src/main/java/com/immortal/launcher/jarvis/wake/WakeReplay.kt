/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Device↔host parity (operator only, fleet `wake_replay {"path": "<16 kHz mono 16-bit WAV>"}`): runs a pushed WAV through
 * the on-device [LiveKitScorer] and returns every 80 ms score, so they can be compared with the Mac bench. The research
 * gate is per-step scores within 0.01. Reads the file only; never opens Jarvis.
 */
internal object WakeReplay {
  fun apply(context: Context, body: JSONObject): JSONObject {
    val file = File(body.optString("path"))
    if (!file.isFile) return JSONObject().put("error", "no such file")
    val pcm = pcm16(file.readBytes()) ?: return JSONObject().put("error", "expected 16 kHz mono 16-bit PCM WAV")
    // "ep": "xnnpack" scores this replay on the XNNPACK execution provider (parity + speed A/B before any live use).
    val xnnpack = body.optString("ep") == "xnnpack"
    val scorer = LiveKitScorer.create(context, xnnpack) ?: return JSONObject().put("error", "livekit model unavailable")
    val n = LiveKitScorer.FRAME_SAMPLES
    val scores = JSONArray()
    var best = 0f
    val started = System.nanoTime()
    try {
      var i = 0
      while (i + n <= pcm.size) {
        val s = scorer.step(FloatArray(n) { pcm[i + it] / 32768f })
        scores.put(Math.round(s * 1e6) / 1e6); if (s > best) best = s; i += n
      }
    } finally { scorer.close() }
    val ms = (System.nanoTime() - started) / 1e6
    val out = JSONObject().put("ep", if (xnnpack) "xnnpack" else "cpu").put("steps", scores.length()).put("max", best.toDouble())
        .put("msPerStep", if (scores.length() > 0) ms / scores.length() else 0.0).put("scores", scores)
    // Stage 3 on the 1.5 s ending at the peak step (the validated window), when an enrollment is staged.
    val peak = (0 until scores.length()).maxByOrNull { scores.getDouble(it) } ?: return out
    val end = minOf(pcm.size, (peak + 1) * n)
    val window = FloatArray(SpeakerVerifier.WINDOW_SAMPLES)
    val start = end - window.size
    for (k in window.indices) { val src = start + k; if (src >= 0) window[k] = pcm[src] / 32768f }
    SpeakerVerifier.create(context)?.let { sv ->
      try {
        val t0 = System.nanoTime(); val sScore = sv.score(window); val sMs = (System.nanoTime() - t0) / 1e6
        out.put("speaker", sScore).put("speakerThreshold", sv.threshold).put("speakerMs", sMs).put("peakStep", peak)
      } finally { sv.close() }
    }
    return out
  }

  /** Samples of a canonical 44-byte-header PCM WAV (16 kHz mono 16-bit), or null. Pure. */
  fun pcm16(wav: ByteArray): ShortArray? {
    if (wav.size < 44 || String(wav, 0, 4) != "RIFF" || String(wav, 8, 4) != "WAVE") return null
    val b = java.nio.ByteBuffer.wrap(wav).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    if (b.getShort(22).toInt() != 1 || b.getInt(24) != 16_000 || b.getShort(34).toInt() != 16) return null
    var off = 12
    while (off + 8 <= wav.size) {
      val id = String(wav, off, 4); val len = b.getInt(off + 4)
      if (id == "data") {
        val end = minOf(wav.size, off + 8 + len); val out = ShortArray((end - off - 8) / 2)
        for (k in out.indices) out[k] = b.getShort(off + 8 + 2 * k)
        return out
      }
      off += 8 + len
    }
    return null
  }
}
