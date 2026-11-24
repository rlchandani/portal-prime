/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.monitor

/**
 * A fixed-capacity circular buffer of the most recent raw (pre-AGC) PCM bytes, so a candidate false-fire can be saved
 * with the ~[WakeMonitorPlan.SNIPPET_MS] of audio that led up to it. Like [com.immortal.launcher.jarvis.wake.WakeAgc]
 * and the capture loop, it writes into one reused array rather than allocating per frame — it runs on the audio thread
 * once every 30 ms — but [snapshot] is a pure read that copies the window out oldest-first and never mutates the ring,
 * so the ordering and wrap-around logic are JVM-tested ([MonitorRingTest]).
 *
 * [capacityBytes] is forced even so the window is always 16-bit-sample aligned.
 */
internal class MonitorRing(capacityBytes: Int) {
  private val buffer = ByteArray(capacityBytes - (capacityBytes and 1)) // drop a stray odd byte: keep samples whole
  private var written = 0L

  val capacity: Int get() = buffer.size

  /** Append the first [length] bytes of [src] (clamped to even), newest last, overwriting the oldest once full. */
  fun append(src: ByteArray, length: Int) {
    if (capacity == 0) return
    val n = length.coerceIn(0, src.size) and 1.inv() // whole samples only
    var i = 0
    var pos = (written % capacity).toInt()
    while (i < n) {
      buffer[pos] = src[i]
      pos = if (pos + 1 == capacity) 0 else pos + 1
      i++
    }
    written += n
  }

  /** The most recent `min(capacity, bytes written)` bytes, oldest-first. A fresh array; the ring is untouched. */
  fun snapshot(): ByteArray {
    if (capacity == 0) return ByteArray(0)
    val size = minOf(written, capacity.toLong()).toInt()
    val out = ByteArray(size)
    // When full the oldest byte sits at the current write position; before that it starts at index 0.
    val start = if (written >= capacity) (written % capacity).toInt() else 0
    for (i in 0 until size) out[i] = buffer[(start + i) % capacity]
    return out
  }

  /** Forget everything buffered (a new capture session starts clean). */
  fun reset() {
    written = 0L
  }
}
