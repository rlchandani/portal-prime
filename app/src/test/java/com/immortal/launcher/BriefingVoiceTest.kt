/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

/** The briefing's reading ends the moment any of what it was allowed to say no longer is, and is not picked up again. */
class BriefingVoiceTest {
  private val household = BriefingAudience(guests = false, personId = null, privateShown = false)
  private val maya = BriefingAudience(guests = false, personId = "maya", privateShown = true)
  private var now = household
  private val heard = mutableListOf<String>()
  private var playing: String? = null
  private fun voice() = BriefingVoice({ now }) { text -> heard += text; playing = text; { playing = null } }

  private val every = listOf(false, true).flatMap { g -> listOf(null, "maya", "arjun").flatMap { p ->
    listOf(false, true).map { BriefingAudience(g, p, it) } } }

  /** The rule spelled out as the set of things each audience may hear; narrower = something said is missing. */
  private fun mayHear(a: BriefingAudience): Set<String> = buildSet {
    add("weather")
    if (!a.guests) add("household")
    a.personId?.let { add("day of $it") }
    if (a.privateShown) add("private items")
  }

  @Test fun everyTransitionStopsExactlyWhenSomethingSaidIsNoLongerAllowed() {
    for (made in every) for (next in every) {
      now = made
      heard.clear(); playing = null
      val voice = voice()
      voice.start("words", made)
      assertEquals("$made may hear its own words", "words", playing)
      now = next
      voice.recheck()
      val fine = mayHear(next).containsAll(mayHear(made))
      assertEquals("$made -> $next", if (fine) "words" else null, playing)
      now = made
      voice.recheck()
      assertEquals("$made -> $next -> back: never picked up again", if (fine) "words" else null, playing)
      assertEquals(listOf("words"), heard)
    }
  }

  @Test fun aTextMadeForAWiderAudienceIsNeverStarted() {
    for (made in every) for (at in every) {
      now = at
      heard.clear()
      voice().start("words", made)
      val fine = mayHear(at).containsAll(mayHear(made)) && (made.guests || !at.guests)
      assertEquals("made for $made, read to $at", fine, heard.isNotEmpty())
    }
  }

  @Test fun onceGuestsWereHereOnlyWordsForGuestsAreReadByThemselves() {
    val voice = voice()
    now = household.copy(guests = true); voice.recheck()
    now = household; voice.recheck()
    voice.start("Dentist at 9", household)
    now = maya
    voice.start("Maya, call the bank", maya)
    assertEquals(emptyList<String>(), heard)
    voice.start("It's 12 degrees", household.copy(guests = true))
    assertEquals("It's 12 degrees", playing)
  }

  @Test fun privateItemsHidingEndsTheirReading() {
    now = maya
    val voice = voice()
    voice.start("Maya, call the bank", maya)
    now = maya.copy(privateShown = false) // the reveal ran out, Hide was tapped, or someone walked up
    voice.recheck()
    assertEquals(null, playing)
    now = maya; voice.recheck()
    assertEquals(null, playing)
  }
}
