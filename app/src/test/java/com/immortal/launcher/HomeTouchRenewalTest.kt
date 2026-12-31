/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.view.MotionEvent
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeTouchRenewalTest {
  private var renewals = 0
  private var clockNs = 0L
  private val lines = ArrayList<String>()

  private fun touches(measuring: Boolean = false): HomeTouchRenewal =
      HomeTouchRenewal(measuring = { measuring }, nowNs = { clockNs }, report = { lines += it }, renew = {
        renewals++
        clockNs += 2_000_000
      })

  private fun HomeTouchRenewal.swipe(end: Int = MotionEvent.ACTION_UP) {
    onTouch(MotionEvent.ACTION_DOWN)
    repeat(100) { onTouch(MotionEvent.ACTION_MOVE) }
    onTouch(end)
  }

  @Test fun theSessionStartsWithTheFirstTouch() {
    touches().onTouch(MotionEvent.ACTION_DOWN)
    assertEquals(1, renewals)
  }

  @Test fun aSwipeRenewsTwiceHoweverManyMovesItHas() {
    touches().swipe()
    assertEquals(2, renewals)
  }

  @Test fun anUnbrokenLongGestureRenewsEveryTenSeconds() {
    val touches = touches()
    touches.onTouch(MotionEvent.ACTION_DOWN)
    repeat(350) { // 35 seconds, ten moves a second
      clockNs += 100_000_000
      touches.onTouch(MotionEvent.ACTION_MOVE)
    }
    assertEquals("the finger down, then after 10, 20 and 30 seconds", 4, renewals)
    touches.onTouch(MotionEvent.ACTION_UP)
    assertEquals(5, renewals)
  }

  @Test fun aGestureTakenAwayRenewsAtItsEndToo() {
    touches().swipe(MotionEvent.ACTION_CANCEL)
    assertEquals(2, renewals)
  }

  @Test fun moreFingersDoNotCount() {
    assertFalse(HomeTouchRenewal.counts(MotionEvent.ACTION_POINTER_DOWN))
    assertFalse(HomeTouchRenewal.counts(MotionEvent.ACTION_POINTER_UP))
  }

  @Test fun everyTouchCountsAgain() {
    val touches = touches()
    repeat(3) { touches.swipe() }
    assertEquals(6, renewals)
  }

  @Test fun oneLinePerGestureAndOnlyWhenAskedFor() {
    touches().swipe()
    assertEquals(emptyList<String>(), lines)
    val measured = touches(measuring = true)
    repeat(2) { measured.swipe() }
    assertEquals(List(2) { "gesture events=102 renewed=2 spent_us=4000" }, lines)
  }

  /** An Activity can't run in these tests, so the one place that must call in is checked in the source. */
  @Test fun homeSendsItsTouchesHere() {
    val home = File("src/main/java/com/immortal/launcher/HomeActivity.kt").readText()
    val dispatch = home.substringAfter("override fun dispatchTouchEvent").substringBefore("\n  }")
    assertTrue("touchRenewal.onTouch(ev.actionMasked)" in dispatch)
    assertFalse("SleepScheduler" in dispatch)
    assertTrue("HomeTouchRenewal { SleepScheduler.onInteraction(this) }" in home)
  }
}
