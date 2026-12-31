/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis

import com.immortal.launcher.Chore
import com.immortal.launcher.ChoreBoard
import com.immortal.launcher.ChoreFixtures
import com.immortal.launcher.ChoreFixtures.MONDAY
import com.immortal.launcher.ChoreFixtures.tick
import com.immortal.launcher.ChoreOps
import com.immortal.launcher.ChoreSchedule
import com.immortal.launcher.ChoreState
import com.immortal.launcher.GuestMode
import com.immortal.launcher.GuestModeState
import com.immortal.launcher.GuestPolicy
import com.immortal.launcher.HomeWidgetStore
import com.immortal.launcher.TickStatus
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** `hearthpane.chores`: what is left today and the week's stars, from the board the Chores card draws. */
class HearthpaneChoresTest {
  private val dishes = Chore("chdish", "Dishes", "bath", "kidleo", 2, ChoreSchedule.Daily, needsOk = true, seq = 1, by = ChoreFixtures.LIVING)
  private var s = ChoreFixtures.state.let { it.copy(chores = it.chores + (dishes.id to dishes)) }
  private var day = MONDAY
  private var lost = false
  private var guests = false
  private var onHome = false
  private var here: String? = null
  private val tool = HearthpaneChores(state = { s }, today = { day }, lost = { lost }, guests = { guests }, onHome = { onHome },
      me = { here })

  private fun call(vararg kv: Pair<String, Any>) = tool.invoke(JSONObject().apply { kv.forEach { (k, v) -> put(k, v) } }.toString())
  private fun said(vararg kv: Pair<String, Any>) = call(*kv).getString("message")
  private fun JSONArray.texts() = (0 until length()).map { getString(it) }

  @Test fun whatIsLeftForAllWithAChoreForAnyoneSaidOnce() {
    assertEquals("Still to do for Leo: Dishes. Still to do for Mia: Make bed. For anyone: Tidy toys.", said())
    for (all in listOf("everyone", "the kids", "All")) assertEquals(said(), said("child" to all))
  }

  @Test fun forOneChild() {
    assertEquals("Still to do for Mia: Make bed. For anyone: Tidy toys.", said("child" to "mia"))
    s = tick(s, "chbed", "kidmia", day, "t1")
    assertEquals("Nothing of Mia's own is left to do. For anyone: Tidy toys.", said("child" to "Mia"))
    s = tick(s, "chtoys", "kidmia", day, "t2")
    assertEquals("Mia has done all of today's chores.", said("child" to "Mia"))
    assertEquals("Still to do for Leo: Dishes. Mia has done all of today's chores.", said())
  }

  @Test fun waitingForAParentIsNeitherOpenNorDone() {
    s = tick(s, "chdish", "kidleo", day, "t1")
    s = tick(s, "chtoys", "kidmia", day, "t2")
    assertEquals("Nothing of Leo's own is left to do. Waiting for a parent's OK: Dishes.", said("child" to "Leo"))
    val leo = call("child" to "Leo").getJSONArray("children").getJSONObject(0)
    assertEquals(emptyList<String>(), leo.getJSONArray("to_do").texts())
    assertEquals(emptyList<String>(), leo.getJSONArray("done").texts())
    assertEquals(listOf("Dishes"), leo.getJSONArray("waiting_for_parent").texts())
    s = tick(s, "chbed", "kidmia", day, "t3")
    assertFalse("done" in said().substringBefore("Mia"))
    s = ChoreFixtures.ok(ChoreOps.approve(s, "t1", ChoreFixtures.LIVING))
    assertEquals("All of today's chores are done.", said())
  }

  @Test fun whatWaitsFromEarlierDaysIsSaidApart() {
    s = tick(s, "chdish", "kidleo", day, "t1")
    day++
    assertEquals("Still to do for Leo: Bath and Dishes. From earlier days, 1 chore still waits for a parent's OK.", said("child" to "Leo"))
    assertEquals("Still to do for Mia: Make bed.", said("child" to "Mia"))
  }

  @Test fun aFreeDay() {
    s = s.copy(chores = mapOf("chbath" to ChoreFixtures.bath))
    assertEquals("No chores today.", said())
    assertEquals("Mia has no chores today.", said("child" to "Mia"))
    day = MONDAY + 1
    assertEquals("a child without any is not brought up", "Still to do for Leo: Bath.", said())
  }

  @Test fun aFreeDayMayBeChoresThatCouldNotBeRead() {
    val note = " Some saved chores couldn't be read on this Portal."
    lost = true
    assertFalse("nobody is without chores", said().endsWith(note))
    s = s.copy(chores = emptyMap())
    assertEquals("No chores today.$note", said())
    assertEquals("Mia has no chores today.$note", said("child" to "Mia"))
    s = s.copy(chores = mapOf(dishes.id to dishes))
    assertEquals("Mia's may be the ones missing", "Still to do for Leo: Dishes.$note", said())
    assertEquals("Still to do for Leo: Dishes.", said("child" to "Leo"))
  }

  @Test fun theWeeksStarsAndTheNewWeek() {
    s = tick(tick(s, "chbed", "kidmia", day, "t1"), "chdish", "kidleo", day, "t2")
    assertEquals("Leo has 0 stars this week. 2 more wait for a parent's OK. Mia has 2 stars of 6 this week: Movie night.", said("stars" to true))
    s = tick(tick(s, "chtoys", "kidmia", day, "t3"), "chbed", "kidmia", day + 1, "t4")
    assertEquals("Mia has 7 stars this week and has reached the goal of 6: Movie night.", said("stars" to true, "child" to "Mia"))
    day = MONDAY + 6
    assertEquals(7, call("child" to "Mia").getJSONArray("children").getJSONObject(0).getInt("stars_this_week"))
    day = MONDAY + 7
    assertEquals("Mia has 0 stars of 6 this week: Movie night.", said("stars" to true, "child" to "Mia"))
  }

  @Test fun theAnswerIsTheCards() {
    s = tick(tick(s, "chbed", "kidmia", day, "t1"), "chdish", "kidleo", day, "t2")
    for (d in MONDAY..MONDAY + 7) {
      day = d
      val rows = call().getJSONArray("children")
      ChoreBoard.today(s, d).forEachIndexed { i, card ->
        val row = rows.getJSONObject(i)
        assertEquals(card.kid.name, row.getString("name"))
        assertEquals(card.items.filter { !it.done }.map { it.chore.title }, row.getJSONArray("to_do").texts())
        assertEquals(card.week.stars, row.getInt("stars_this_week"))
        assertEquals(card.week.pending, row.getInt("stars_waiting"))
      }
    }
  }

  @Test fun anUnknownChildIsAskedAbout() {
    val r = call("child" to "Zoe")
    assertFalse(r.getBoolean("ok"))
    assertTrue(r.getBoolean("needs_child"))
    assertEquals("There's no child by that name in Chores. Ask which one: Leo and Mia.", r.getString("message"))
    lost = true
    assertTrue(said("child" to "Zoe").endsWith("Some saved chores couldn't be read on this Portal."))
  }

  @Test fun meIsTheChildWhoseHomeIsShowing() {
    assertEquals("I can't tell which child is asking. Ask which one: Leo and Mia.", said("child" to "me"))
    here = "Mia Example"
    assertEquals(said("child" to "Mia"), said("child" to "me"))
    here = "A Grown-up"
    assertTrue(call("child" to "me").getBoolean("needs_child"))
  }

  @Test fun twoChildrenWithTheSameFirstName() {
    val twins = listOf("Sam Lee", "Sam Ray").mapIndexed { i, n -> ChoreFixtures.mia.copy(id = "kidsam$i", name = n) }
    s = s.copy(kids = twins.associateBy { it.id })
    assertTrue(call("child" to "Sam").getBoolean("needs_child"))
    assertEquals("Sam Ray", call("child" to "sam ray").getJSONArray("children").getJSONObject(0).getString("name"))
  }

  @Test fun aPrivateTitleIsNotReadOut() {
    s = s.copy(chores = mapOf("chp" to dishes.copy(id = "chp", title = "Private: Medicine")))
    val r = call().toString() + call("stars" to true)
    assertEquals("Still to do for Leo: Private.", said())
    assertFalse("Medicine" in r)
  }

  @Test fun guestsHearNothingWithoutTheCardOnHome() {
    guests = true
    for (r in listOf(call(), call("child" to "Mia"), call("stars" to true))) {
      assertEquals("I can't tell that in guest mode.", r.getString("message"))
      assertFalse(r.has("children"))
    }
  }

  @Test fun guestsHearWhatTheCardShowsAndNoMore() {
    s = tick(s, "chdish", "kidleo", day, "t1")
    day++
    val family = said("child" to "Leo")
    guests = true
    onHome = true
    assertEquals("Still to do for Leo: Bath and Dishes.", said("child" to "Leo"))
    assertTrue("earlier days are not on the card", family.startsWith("Still to do for Leo: Bath and Dishes. From earlier days"))
  }

  @Test fun theCardCountsOnlyWhenItIsOnHomeAndNotHidden() {
    val chores = HomeWidgetStore.custom(HomeWidgetStore.KIND_CHORES)
    val countdown = HomeWidgetStore.custom(HomeWidgetStore.KIND_COUNTDOWN)
    assertFalse(GuestPolicy.showsOnHome(HomeWidgetStore.KIND_CHORES, listOf(countdown)))
    try {
      GuestMode.set(GuestModeState(active = true, untilMs = null))
      assertTrue(GuestPolicy.showsOnHome(HomeWidgetStore.KIND_CHORES, listOf(countdown, chores)))
      assertFalse(GuestPolicy.showsOnHome(HomeWidgetStore.KIND_COUNTDOWN, listOf(countdown, chores)))
    } finally {
      GuestMode.set(GuestModeState.OFF)
    }
  }

  @Test fun noneIsNotUnreadable() {
    s = ChoreState()
    assertTrue(call().getBoolean("ok"))
    assertTrue(said().startsWith("No chores are set up yet."))
    lost = true
    assertFalse(call().getBoolean("ok"))
    assertEquals("Some saved chores couldn't be read on this Portal.", said())
  }

  @Test fun askingToTickOffChangesNothing() {
    val before = s
    for (action in listOf("done", "approve", "undo")) call("action" to action, "child" to "Mia", "title" to "Make bed")
    assertEquals(before, s)
    assertTrue(s.ticks.values.none { it.status == TickStatus.APPROVED })
    assertTrue(tool.invoke("[").has("error"))
  }
}
