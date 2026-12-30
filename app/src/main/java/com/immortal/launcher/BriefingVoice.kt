/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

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

/**
 * One opening of the briefing. Turning the Portal builds the page again, but it is still the same opening: the reading
 * goes on, is never begun a second time, and the time limits count from the first page. Main thread only.
 */
internal class BriefingOpening(
    /** On the clock of [nowMs]. */
    val openedAtMs: Long,
    /** The reading of this opening has begun, or was refused: nothing more is read by itself. */
    spoken: Boolean,
    private val nowMs: () -> Long,
    /** What may be heard now; asked with whether [holdOver] is reached. */
    allowed: (holdOver: Boolean) -> BriefingAudience,
    read: (String) -> () -> Unit,
) {
  var spoken = spoken
    private set
  private val held = MutableStateFlow(leftMs(BriefingPersonalPolicy.PRIVATE_HOLD_MS) == 0L)
  /** [BriefingPersonalPolicy.PRIVATE_HOLD_MS] passed: private items hide until Home looks again. */
  val holdOver: StateFlow<Boolean> = held
  private val voice = BriefingVoice({ allowed(held.value) }, read)

  /** What is left of a time [limitMs] that began with the opening. */
  fun leftMs(limitMs: Long): Long = (limitMs - (nowMs() - openedAtMs).coerceAtLeast(0L)).coerceAtLeast(0L)

  fun endHold() {
    held.value = true
  }

  /** Reads [text] unless this opening had its reading. [madeFor] as in [BriefingVoice.start]. */
  fun readOnce(text: String, madeFor: BriefingAudience) {
    if (spoken) return
    spoken = true
    voice.start(text, madeFor)
  }

  fun recheck() = voice.recheck()

  /** The page is not on the screen any more. [turning]: only to be built again at once, and the voice goes on. */
  fun pageStopped(turning: Boolean) {
    if (!turning) end()
  }

  fun end() = voice.stop()
}
