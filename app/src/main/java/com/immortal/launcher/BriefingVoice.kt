/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Who may hear the morning briefing. It is read once per opening, and something private that starts while it is
 * reading ends it at once: Guest mode turning on (here, from a phone or on a schedule), or the recognised person's
 * Home no longer showing (a pause, "Not you?", they left). What was cut off never starts again, and once guests have
 * been here nothing meant for the household is read by itself after they go. Main thread only; no Android, so tests
 * drive it with fakes.
 */
internal class BriefingVoice(
    private val guestsNow: () -> Boolean,
    /** Starts reading and returns the handle that silences it, engine queue included. */
    private val read: (String) -> () -> Unit,
) {
  private var silence: () -> Unit = {}
  private var readingFor: String? = null
  private var sawGuests = false

  /**
   * [builtForGuests]: [text] was filtered for Guest mode. A text built before Guest mode changed is stale and is
   * never read. [personId]: whose personal briefing it is, or null for the household's.
   */
  fun start(text: String, builtForGuests: Boolean, personId: String?) {
    val guests = guestsNow()
    if (guests) sawGuests = true
    if (builtForGuests != guests || (!guests && sawGuests)) return
    stop()
    readingFor = personId
    silence = read(text)
  }

  /** Guest mode as it is now, on every change. */
  fun guestModeChanged() {
    if (!guestsNow()) return
    sawGuests = true
    stop()
  }

  /** Whose personal briefing is on screen now (null: the household's). A reading made for someone else ends. */
  fun showing(personId: String?) {
    if (readingFor != null && readingFor != personId) stop()
  }

  fun stop() {
    silence()
    silence = {}
    readingFor = null
  }
}
