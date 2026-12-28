/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.DateTimeException
import java.time.Instant
import java.time.OffsetDateTime
import org.json.JSONObject

/** What one connection of [RoomLookListener] needs. [toString] is redacted. */
internal class RoomLookLine private constructor(val target: RoomLookTarget, val token: String, val button: String, val userId: String) {
  override fun toString(): String = "RoomLookLine(hidden)"

  companion object {
    /** Null unless [pairing] was made with exactly this saved connection. Its own address is used, which is always https. */
    fun of(pairing: RoomLookPairing?, url: String, token: String): RoomLookLine? =
        if (pairing == null || RoomLookPairing.mark(url, token) != pairing.haMark) null
        else RoomLookLine(pairing.target, token, pairing.button, pairing.userId)
  }
}

/**
 * Which changes of the paired button are a new press by [userId]. The state of a Home Assistant button is the time of
 * its last press, by Home Assistant's own clock, so comparing those times needs no clock of ours. One of these lives as
 * long as the permission: what it has seen holds across reconnects. Not thread-safe.
 */
internal class RoomLookPresses(private val userId: String) {
  private var last: Instant? = null

  /** The button's [state] as it is right after subscribing: that press, and every one before it, is old. */
  fun seen(state: String?) { time(state)?.let(::remember) }

  /** Counts every press, whoever made it, and says yes to a new one by the paired person. */
  fun accepts(old: JSONObject?, new: JSONObject?): Boolean {
    if (new == null) return false
    val pressed = time(new.optString("state")) ?: return false
    val before = last
    remember(pressed)
    // Home Assistant restoring a button that was gone is no press.
    if (old == null || old.optString("state") == UNAVAILABLE) return false
    if (before != null && pressed <= before) return false
    return byPairedUser(new.optJSONObject("context") ?: return false)
  }

  /** An automation has no user; something set off by another event has a parent. */
  private fun byPairedUser(context: JSONObject): Boolean = context.optString("user_id") == userId && context.isNull("parent_id")

  private fun remember(at: Instant) {
    val known = last
    if (known == null || at > known) last = at
  }

  private fun time(state: String?): Instant? = try {
    state?.let { OffsetDateTime.parse(it).toInstant() }
  } catch (_: DateTimeException) {
    null // "unknown" (never pressed) or "unavailable"
  }

  private companion object {
    const val UNAVAILABLE = "unavailable"
  }
}
