/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** What nobody could see during a call is told once when it is over. */
class LateNoteTest {
  private val device = AlarmTestDevice()
  private val household = ScreenOwner.cards
  private val told = mutableListOf<Pair<String, String>>()
  private val real = LateNote.tell
  private val realReady = LateNote.ready
  private var ready = true

  @After fun clear() { LateNote.tell = real; LateNote.ready = realReady; ScreenOwner.cards = household; CallNow.flow.value = CallState(); RingNotes.clearAll() }

  @Test fun theCardsThatAreTooOldAreToldTogetherAndOnce() = device.use {
    LateNote.tell = { title, rest -> told += title to rest }
    LateNote.ready = { ready }
    ready = false
    val late = mutableListOf("Doorbell at 7:42" to "Front door · Hall", "Dinner’s ready" to "From the Den at 7:50")
    ScreenOwner.cards = listOf(object : ScreenOwner.WaitingCard {
      override fun stepAside() = Unit
      override fun stepBack(context: android.content.Context) { late.forEach { (a, b) -> LateNote.add(a, b) }; late.clear() }
    })
    ScreenOwner.callTurned(context)
    assertEquals("nowhere to show it yet", 0, told.size)
    ready = true
    LateNote.show()
    assertEquals(listOf("Doorbell at 7:42 · Front door · Hall" to "Dinner’s ready · From the Den at 7:50"), told)
    ScreenOwner.callTurned(context)
    assertEquals("once", 1, told.size)
    late += "Doorbell at 8:10" to ""
    ScreenOwner.callTurned(context)
    assertEquals("the end of the call itself tells it", "Doorbell at 8:10" to "", told.last())
  }

  private fun told(vararg what: String, more: Int = 0): Pair<String, String> {
    LateNote.tell = { title, rest -> told += title to rest }
    LateNote.ready = { true }
    what.forEach { LateNote.add(it, "") }
    LateNote.andMore(more)
    LateNote.show()
    return told.last()
  }

  @Test fun whatDoesNotFitIsCounted() {
    assertEquals("a" to "b\nc", told("a", "b", "c"))
    assertEquals("a" to "b\nand 2 more", told("a", "b", "c", "d"))
    assertEquals("also what nobody kept", "a" to "b\nand 4 more", told("a", "b", "c", "d", more = 2))
    assertEquals("a" to "and 1 more", told("a", more = 1))
  }

  @Test fun theCallPageSaysTheTimeFirst() {
    fun card(time: String) = DinnerCardModel("Dinner’s ready", "plate", "From the Den at 7:50 PM", "", "", quiet = false, time = time)
    assertEquals("7:50 PM · Dinner’s ready · From the Den", card("7:50 PM").onCall)
    assertEquals("Dinner’s ready · From the Den at 7:50 PM", card("").onCall)
  }

  @Test fun aMissingLineLeavesNoDot() = assertEquals("Doorbell at 7:42", LateNote.line("Doorbell at 7:42", ""))
}
