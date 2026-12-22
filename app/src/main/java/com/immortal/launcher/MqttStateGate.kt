/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/**
 * Decides when a changed value goes on the wire: at once if its topic has been quiet for the gap,
 * otherwise once at the end of it with the newest value, so a dragged volume slider sends a few
 * messages and still ends on the right number. Not thread-safe; the MQTT worker owns it.
 */
internal class MqttStateGate {
  private class Topic(var sent: String? = null, var sentAt: Long? = null, var pending: String? = null, var dueAt: Long? = null)

  private val topics = HashMap<String, Topic>()

  fun sent(key: String): String? = topics[key]?.sent

  /**
   * Offer the current value. Returns how long to wait before calling [take], or null when there is
   * nothing to schedule: the value is unchanged, or an earlier call already covers it.
   */
  fun offer(key: String, value: String, nowMs: Long, gapMs: Long): Long? {
    val t = topics.getOrPut(key) { Topic() }
    if (value == t.sent) {
      cancel(key)
      return null
    }
    t.pending = value
    val due = max(nowMs, t.sentAt?.plus(gapMs) ?: nowMs)
    val scheduled = t.dueAt
    if (scheduled != null && scheduled <= due) return null
    t.dueAt = due
    return due - nowMs
  }

  /** The value to send now, or null when it was cancelled, replaced by an earlier send, or is not due. */
  fun take(key: String, nowMs: Long): String? {
    val t = topics[key] ?: return null
    val due = t.dueAt ?: return null
    if (nowMs < due) return null
    val value = t.pending
    cancel(key)
    if (value == null) return null
    t.sent = value
    t.sentAt = nowMs
    return value
  }

  /** The value went back to what was last sent: forget the change that was waiting. */
  fun cancel(key: String) {
    topics[key]?.apply { pending = null; dueAt = null }
  }

  /** Send the next offer even if nothing changed, still keeping the gap. */
  fun forget(key: String) {
    topics[key]?.sent = null
  }

  fun reset() = topics.clear()
}

/** Which sensor readings matter, and how soon. A raw light sensor reports several times a second. */
internal object MqttAmbientPolicy {
  const val DRIFT_GAP_MS = 30_000L
  /** Someone switched a lamp on or off: automations wait for this one. */
  const val JUMP_GAP_MS = 2_000L
  private const val LIGHT_NOISE = 0.10
  private const val LIGHT_JUMP_LUX = 10.0
  private const val LIGHT_JUMP_RATIO = 2.0

  /** The gap [next] must respect, or null when it is only noise around [sent]. */
  fun gapMs(kind: MqttExtra, sent: Double?, next: Double): Long? {
    if (sent == null) return JUMP_GAP_MS
    val change = abs(next - sent)
    return when (kind) {
      MqttExtra.ILLUMINANCE -> when {
        change < max(1.0, sent * LIGHT_NOISE) -> null
        change >= LIGHT_JUMP_LUX && max(next, sent) >= LIGHT_JUMP_RATIO * minOf(next, sent) -> JUMP_GAP_MS
        else -> DRIFT_GAP_MS
      }
      MqttExtra.TEMPERATURE -> DRIFT_GAP_MS.takeIf { change >= 0.2 }
      MqttExtra.HUMIDITY -> DRIFT_GAP_MS.takeIf { change >= 1.0 }
      MqttExtra.PRESSURE -> DRIFT_GAP_MS.takeIf { change >= 0.5 }
      else -> null
    }
  }

  /** Always a dot decimal: Home Assistant reads "21,4" as text. Null for an unusable reading. */
  fun format(kind: MqttExtra, value: Double): String? {
    if (!value.isFinite()) return null
    val decimals = if (kind == MqttExtra.TEMPERATURE || kind == MqttExtra.PRESSURE) 1 else 0
    return String.format(Locale.US, "%.${decimals}f", value)
  }
}
