/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.json.JSONObject

/**
 * The on-the-wire body of a "wake claim" broadcast over [com.immortal.launcher.HouseholdBus].
 *
 * The signed envelope already carries the sender's deviceId (`from`) and timestamp, so the body
 * holds only the two things arbitration needs that the envelope doesn't: the clarity [score] and a
 * human [room] label for logging. Deliberately tiny (two short keys) to stay well under the bus's
 * 1400-char datagram limit. Everything is parsed defensively — a foreign or malformed body yields
 * null and is dropped, never trusted.
 */
internal object WakeClaimCodec {
  /** Household message type. Must match `^[a-z][a-z0-9_]{1,31}$` (see HouseholdMessage). */
  const val TYPE = "wake_claim"

  private const val KEY_SCORE = "s"
  private const val KEY_ROOM = "r"
  private const val MAX_ROOM_CHARS = 48

  /** A parsed, validated peer claim body. [score] is clamped to 0..1; [room] is for logging only. */
  data class Parsed(val score: Float, val room: String)

  fun encode(score: Float, room: String): JSONObject =
      JSONObject()
          .put(KEY_SCORE, score.coerceIn(0f, 1f).toDouble())
          .put(KEY_ROOM, room.take(MAX_ROOM_CHARS))

  /** Parses a received body, or null if the score is missing/out of range or the shape is wrong. */
  fun parse(body: JSONObject): Parsed? {
    val raw = (body.opt(KEY_SCORE) as? Number)?.toFloat() ?: return null
    if (raw.isNaN() || raw < 0f || raw > 1f) return null
    val room = (body.opt(KEY_ROOM) as? String)?.take(MAX_ROOM_CHARS).orEmpty()
    return Parsed(score = raw, room = room)
  }
}
