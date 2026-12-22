/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** What the briefing may hold right now, or what one reading was allowed to hold when it was made. */
internal data class BriefingAudience(
    /** Guest mode: no household calendar, list or personal part. */
    val guests: Boolean,
    /** Whose personal briefing, or null for the household's. */
    val personId: String?,
    /** That person's private items (reminders, private events) are showing. */
    val privateShown: Boolean,
) {
  /**
   * Whether words made for this audience may still be heard by [now]. False as soon as anything narrowed: guests are
   * here, the person's Home stopped showing (or it is someone else's), or their private items hid. Wider is fine. Pure.
   */
  fun stillAllowedFor(now: BriefingAudience): Boolean =
      (guests || !now.guests) && (personId == null || personId == now.personId) && (!privateShown || now.privateShown)
}

/**
 * Reads the morning briefing aloud, once per opening, only while everything it was allowed to say still is. When
 * [allowed] becomes narrower than the reading's own audience it ends at once, engine queue included, and never starts
 * again; once guests have been here, nothing meant for the household is read by itself after they go. Main thread only.
 */
internal class BriefingVoice(
    private val allowed: () -> BriefingAudience,
    /** Starts reading and returns the handle that silences it, engine queue included. */
    private val read: (String) -> () -> Unit,
) {
  private var silence: () -> Unit = {}
  private var saying: BriefingAudience? = null
  private var sawGuests = false

  /** [madeFor]: what [text] was allowed to hold when it was built; a text that is out of date by now is not read. */
  fun start(text: String, madeFor: BriefingAudience) {
    val now = allowed()
    sawGuests = sawGuests || now.guests
    if (!madeFor.stillAllowedFor(now) || (sawGuests && !madeFor.guests)) return
    stop()
    saying = madeFor
    silence = read(text)
  }

  /** Guest mode, who is recognised, or what is hidden changed. */
  fun recheck() {
    val now = allowed()
    sawGuests = sawGuests || now.guests
    if (saying?.stillAllowedFor(now) == false) stop()
  }

  fun stop() {
    silence()
    silence = {}
    saying = null
  }
}
