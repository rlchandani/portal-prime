/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.LanLink.BACK
import com.immortal.launcher.LanLink.LOST
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A lost stream is said at once and tried again for an hour; only a person's tap joins another broadcast. */
class IntercomListeningTest {
  /** One connection: how long it plays, whether the room then ends it, and which broadcast it is. */
  private data class Link(val ms: Long, val ends: Boolean = false, val broadcast: String = "a")

  private var now = 0L
  private var open = true
  private val told = mutableListOf<LanLink>()
  private val waits = mutableListOf<Long>()
  private val first = mutableListOf<Boolean>()
  private val left = mutableListOf<Link>()
  private var attempts = 0

  /** [links]: what each attempt gives, null for a failed one. After them: [then], or the page closes. */
  private fun listen(vararg links: Link?, roomCloses: Boolean = false, then: (() -> Link?)? = null): LanAudioEnd? {
    val queue = ArrayDeque(links.toList())
    return IntercomListening<Link>({ open },
        connect = { attempts++; if (queue.isNotEmpty()) queue.removeFirst() else if (then != null) then() else { open = false; null } },
        play = { now += it.ms; it.ends }, same = { a, b -> a.broadcast == b.broadcast }, leave = { left += it },
        pause = { waits += it; now += it }, now = { now }, tell = { told += it }, roomCloses = { roomCloses }).run { first += it }
  }

  @Test fun listeningEndsAfterTwoHoursWhateverWay() {
    val twoHours = 2 * 60 * 60_000L
    assertEquals(LanAudioEnd.LIMIT_REACHED, listen(Link(twoHours)))
    assertTrue("its time was over, nothing was lost", told.isEmpty())
    now = 0L
    assertEquals("also while it reconnects", LanAudioEnd.LIMIT_REACHED, listen(Link(twoHours - 20_000), then = { null }))
  }

  @Test fun aRoomThatClosesByItselfIsNotTriedForAnHour() {
    assertEquals(LanAudioEnd.ROOM_CLOSED, listen(Link(60_000), roomCloses = true, then = { null }))
    assertTrue("$waits", waits.sum() in IntercomWait.SILENT_MS..IntercomWait.SILENT_MS + 3_000L)
    assertEquals("a second, then every 2.5 s", setOf(1_000L, 2_500L), waits.toSet())
    assertNull("back in time", listen(Link(60_000), null, Link(60_000), roomCloses = true))
  }

  @Test fun aStallIsToldAndRetriedUntilItIsBack() {
    assertNull(listen(Link(60_000), null, null, Link(60_000)))
    assertEquals(listOf(true), first)
    assertEquals(listOf(LOST, BACK, LOST), told)
    assertEquals(listOf(1_000L, 2_000L, 5_000L, 1_000L), waits)
  }

  @Test fun retriesStopAfterAnHourWithAReason() {
    assertEquals(LanAudioEnd.GAVE_UP, listen(Link(60_000), then = { null }))
    assertEquals(listOf(LOST), told)
    val tried = waits.sum()
    assertTrue("$tried", tried in IntercomListening.GIVE_UP_MS..IntercomListening.GIVE_UP_MS + 15_000L)
    assertEquals(60 * 60_000L, IntercomListening.GIVE_UP_MS)
  }

  @Test fun aLinkThatOnlyFlickersDoesNotStartTheHourAgain() {
    assertEquals(LanAudioEnd.GAVE_UP, listen(Link(60_000), then = { if (attempts % 50 == 0) Link(500) else null }))
    assertTrue("$now", now < 60_000L + IntercomListening.GIVE_UP_MS + 60_000L)
    assertTrue("the screen told every change", told.count { it == BACK } == told.count { it == LOST } - 1 && BACK in told)
  }

  @Test fun aSteadyLinkGivesTheNextLossItsOwnHour() {
    val fiftyMinutes = arrayOfNulls<Link>(200)
    assertNull(listen(Link(60_000), *fiftyMinutes, Link(20_000), *fiftyMinutes, Link(20_000)))
    assertTrue(waits.sum() > IntercomListening.GIVE_UP_MS)
    assertEquals(listOf(LOST, BACK, LOST, BACK, LOST), told)
  }

  @Test fun aBroadcastEndedOnPurposeEndsListeningAtOnce() {
    assertEquals(LanAudioEnd.ROOM_ENDED, listen(Link(60_000, ends = true)))
    assertTrue("no loss, no retry", told.isEmpty() && waits.isEmpty())
    assertEquals(1, attempts)
    assertEquals(LanAudioEnd.ROOM_ENDED, listen(Link(60_000), null, Link(5_000, ends = true)))
  }

  @Test fun aLaterBroadcastIsNeverJoined() {
    val later = Link(60_000, broadcast = "b")
    assertEquals(LanAudioEnd.NEW_BROADCAST, listen(Link(60_000), null, later))
    assertEquals("it is told that nobody stayed", listOf(later), left)
    assertEquals(listOf(LOST), told)
  }

  @Test fun aLinkThatKeepsBreakingKeepsSlowingDown() {
    listen(Link(60_000), Link(500), Link(500), Link(500), Link(60_000))
    assertEquals(listOf(1_000L, 2_000L, 5_000L, 10_000L, 1_000L), waits)
  }

  @Test fun aFirstConnectionThatFailsIsOnlyReported() {
    assertNull(listen(null))
    assertEquals(listOf(false), first)
    assertTrue(told.isEmpty() && waits.isEmpty())
  }

  @Test fun closingThePageSaysNothingMore() {
    IntercomListening<Unit>({ open }, { }, { open = false; false }, { _, _ -> true }, { }, { waits += it }, { now }, { told += it }).run { first += it }
    assertEquals(listOf(true), first)
    assertTrue(told.isEmpty() && waits.isEmpty())
  }

  @Test fun theAlertSoundsAtMostOnceInTenMinutes() {
    val gate = IntercomAlertGate()
    val minute = 60_000L
    assertEquals(listOf(true, false, false, true, false, true),
        listOf(0L, 1L, 10 * minute - 1, 10 * minute, 19 * minute, 20 * minute).map(gate::sounds))
  }

  @Test fun everyEndSaysThatNobodyIsListeningAnyMore() {
    (LanAudioEnd.entries - LanAudioEnd.NOBODY_LISTENED).forEach { assertTrue(it.text, "listening" in it.text) }
  }
}
