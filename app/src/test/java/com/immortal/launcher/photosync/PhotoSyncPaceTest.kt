package com.immortal.launcher.photosync

import org.junit.Assert.*
import org.junit.Test

class PhotoSyncPaceTest {
  private val minute = 60_000L

  /** The minutes of a day at which a signal every minute leads to an exchange. */
  private fun exchanges(pace: PhotoSyncPace, completed: Boolean): List<Int> = (0 until 24 * 60).filter { at ->
    val due = pace.due("peer", "a|b", at * minute)
    if (due) pace.tried("peer", "a|b", at * minute, completed)
    due
  }

  @Test fun portalsThatCannotAgreeExchangeLessAndLess() {
    val at = exchanges(PhotoSyncPace(), completed = true)
    assertEquals(listOf(0, 1, 2, 3, 5, 9, 17, 33, 65, 125, 185), at.take(11))
    assertTrue("then hourly", at.drop(9).zipWithNext().all { (a, b) -> b - a == 60 })
  }

  @Test fun aFailedExchangeIsTriedAgainAtTheUsualPace() {
    assertEquals(24 * 60, exchanges(PhotoSyncPace(), completed = false).size)
  }

  @Test fun anyChangeOrAnotherPeerIsNotHeldBack() {
    val pace = PhotoSyncPace()
    exchanges(pace, completed = true)
    val now = 24 * 60 * minute
    assertFalse(pace.due("peer", "a|b", now))
    assertTrue(pace.due("peer", "a|c", now))
    assertTrue(pace.due("another", "a|b", now))
    pace.tried("peer", "a|c", now, completed = true)
    assertFalse("but never twice at once", pace.due("peer", "a|d", now + PhotoSyncPace.MIN_GAP_MS - 1))
    assertTrue(pace.due("peer", "a|c", now + PhotoSyncPace.MIN_GAP_MS))
  }
}
