/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.ReminderFixtures.leela
import com.immortal.launcher.ReminderFixtures.maya
import com.immortal.launcher.ReminderFixtures.people
import com.immortal.launcher.ReminderFixtures.reminder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How many reminders a personal Home draws, and what its last line may say about the others. */
class RemindersCardLayoutTest {
  private val high = 1_000f

  private fun card(open: Int, private: Int = 0, household: Int = 0, hide: Boolean = false): ReminderVisibility.HomeCard {
    val mine = (1..private).map { reminder("rpriv%04d".format(it), "Private $it", maya, private = true, due = 1_000L + it) } +
        (1..open).map { reminder("ropen%04d".format(it), "Open $it", maya, due = 2_000L + it) }
    val home = (1..household).map { reminder("rhome%04d".format(it), "Home $it", due = 3_000L + it) }
    return ReminderVisibility.homeCard(ReminderState((mine + home).associateBy { it.id }), maya, people, hide)
  }
  private fun layout(card: ReminderVisibility.HomeCard, height: Float = high, font: Float = 1f, canReveal: Boolean = false) =
      RemindersCardLayout.of(card, height, font, canReveal)

  /** The height of [rows] rows at normal letters. */
  private fun rows(rows: Int): Float = rows * 58f - 6f

  @Test fun upToFiveNeedNoLine() {
    for (n in 1..5) assertEquals(RemindersCardLayout(n, 0), layout(card(n)))
    assertNull(layout(card(5)).line)
  }

  @Test fun moreThanFiveAreCounted() {
    assertEquals(listOf("and 1 more", "and 3 more", "and 7 more"), listOf(6, 8, 12).map { layout(card(it)).line })
    assertEquals("the household's come last, so they count too", "and 2 more", layout(card(5, household = 2)).line)
  }

  @Test fun theLineTakesTheFifthRowsPlaceWhereOnlyFiveFit() {
    assertEquals(RemindersCardLayout(5, 0), layout(card(5), rows(5)))
    assertEquals(RemindersCardLayout(4, 2), layout(card(6), rows(5)))
    assertEquals("five rows and the line", RemindersCardLayout(5, 1), layout(card(6), rows(6)))
  }

  @Test fun aRowThatWouldBeCutIsLeftOutAndCounted() {
    assertEquals(RemindersCardLayout(3, 2), layout(card(5), rows(5) - 1f))
    assertEquals("1 reminder", layout(card(1), rows(1) - 1f).line)
    assertEquals("6 reminders", layout(card(6), rows(1)).line)
    assertEquals(RemindersCardLayout(0, 6), layout(card(6), -20f))
  }

  /** The line must not say how many private ones there are beside those the pill counts. */
  @Test fun whilePrivateOnesHideOnlyTheOthersAreCounted() {
    val hidden = card(open = 2, private = 7, household = 1, hide = true)
    assertEquals(5, hidden.privateHidden)
    assertEquals("and 3 more", layout(hidden).line)
    assertEquals("the owner alone sees the real number", "and 5 more", layout(card(open = 2, private = 7, household = 1)).line)
    assertNull("nothing but private ones", layout(card(open = 0, private = 9, hide = true)).line)
    assertNull("also when some don't fit", layout(card(open = 0, private = 9, hide = true), rows(3)).line)
  }

  @Test fun theLineSpeaksOnlyForTheOnesItCounts() {
    assertEquals(listOf("ropen0005", "ropen0006"), card(6).unseen(4))
    assertEquals("never for a hidden private one", listOf("ropen0001", "ropen0002", "rhome0001"),
        card(open = 2, private = 7, household = 1, hide = true).unseen(5))
  }

  @Test fun theListHasEveryOneThatMayBeReadAndNoTraceOfTheOthers() {
    assertEquals(10, card(open = 2, private = 7, household = 1).listed.size)
    val hidden = card(open = 2, private = 7, household = 1, hide = true)
    assertEquals(listOf("Open 1", "Open 2", "Home 1"), hidden.listed.map { it.reminder.title })
    val kid = (1..7).associate { "rkid$it" to reminder("rkid$it", "Swim $it", leela, private = true) }
    assertEquals("kids have nothing private", 7,
        ReminderVisibility.homeCard(ReminderState(kid), leela, people, hidePrivate = true).listed.size)
  }

  @Test fun thePillAndLargeLettersKeepTheirRoom() {
    val hidden = card(open = 6, private = 1, hide = true)
    assertEquals(5, layout(hidden, rows(6) + 12f + 42f).rows)
    assertEquals(4, layout(hidden, rows(6) + 12f + 41f).rows)
    assertEquals("Show makes it higher", 4, layout(hidden, rows(6) + 12f + 67f, canReveal = true).rows)
    assertEquals(5, layout(hidden, rows(6) + 12f + 68f, canReveal = true).rows)
    assertEquals("at 1.3", 4, layout(hidden, rows(6) + 12f + 68f, font = 1.3f, canReveal = true).rows)
    assertTrue(layout(card(6), rows(5), font = 1.5f).rows < layout(card(6), rows(5)).rows)
  }
}
