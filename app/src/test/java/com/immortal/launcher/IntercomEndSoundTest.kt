/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.IntercomAskBook.Status
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A parent is listening and something takes the page: the two pings always come, unless the parent left it. */
class IntercomEndSoundTest {
  private val device = AlarmTestDevice()
  private val household = ScreenOwner.cards
  private val asking = MutableStateFlow<Status>(Status.Idle)
  private var nowMs = 0L
  private val touchMs = 50_000L
  private val due = mutableListOf<Pair<Long, () -> Unit>>()
  /** When the two pings sounded, in ms after the page went. */
  private val heard = mutableListOf<Long>()
  private val sound = IntercomEndSound({ delayMs, block -> due += (nowMs + delayMs) to block }) { heard += nowMs }
  private val ending = IntercomAskEnding(asking, null, sound::ring)

  @Before @After fun clear() {
    ScreenOwner.cards = emptyList(); CriticalTakeover.set(null, false); ScreenOwner.cards = household
    CallNow.flow.value = CallState(); RoutineScreenState.running = false; RoutineScreenState.visible = false
    PersonHere.resetForTest()
  }

  private fun listening() {
    asking.value = Status.Listening(IntercomAskBook.Peer("den-id", "Den", "host"), "a1b2c3d4e5f60718", 0L)
    nowMs = 0L; due.clear(); heard.clear()
  }

  /** The page goes as it does in the app: with whatever is true about this Portal at that moment. */
  private fun AlarmTestDevice.pageGoes(msAfterTheTouch: Long = 0L) =
      ending.byLeaving(context, person = PersonHere.left(touchMs + msAfterTheTouch))

  private fun pass(ms: Long) {
    val until = nowMs + ms
    while (true) {
      val next = due.filter { it.first <= until }.minByOrNull { it.first } ?: break
      due.remove(next); nowMs = next.first; next.second()
    }
    nowMs = until
  }

  private fun ring(silent: Boolean) {
    CallNow.flow.value = CallState(call = ActiveCall("0123456789abcdef", CallContact("22222222-2222-2222-2222-222222222222", "Kitchen"),
        CallDirection.INCOMING, CallKind.CALL, true, CallPhase.RINGING, 0L, 0L, cameraOn = false, silent = silent))
  }

  @Test fun aSilentCallInQuietHoursIsToldAtOnce() = device.use {
    listening(); ring(silent = true)
    pageGoes(); pass(60_000L)
    assertEquals(listOf(0L), heard)
  }

  @Test fun aCallThatRingsIsHeardFirst() = device.use {
    listening(); ring(silent = false)
    pageGoes(); pass(60_000L)
    assertEquals(listOf(IntercomEndSound.RING_FIRST_MS), heard)
  }

  @Test fun theSunriseLightIsTold() = device.use {
    listening(); WakeLightState.started(20, true)
    pageGoes(); pass(60_000L)
    assertEquals(listOf(0L), heard)
  }

  @Test fun aPictureRoutineIsTold() = device.use {
    listening(); RoutineScreenState.running = true
    pageGoes(); pass(60_000L)
    assertEquals(listOf(0L), heard)
  }

  @Test fun anAlarmIsNeverSoundedOverAndIsFollowedByThePings() = device.use {
    listening(); AlarmRinging.started(0, "Work")
    pageGoes(); pass(90_000L)
    assertEquals("it still rings", emptyList<Long>(), heard)
    AlarmRinging.dismissForTest(); pass(5_000L)
    assertEquals("right after it", 1, heard.size)
    assertTrue("$heard", heard.single() in 90_000L..91_000L)
  }

  @Test fun aCriticalAlertIsNotSoundedOverEither() = device.use {
    ScreenOwner.cards = emptyList()
    listening(); CriticalTakeover.set(context, true)
    pageGoes(); pass(30_000L)
    assertEquals(emptyList<Long>(), heard)
    CriticalTakeover.set(context, false); pass(5_000L)
    assertEquals(1, heard.size)
  }

  /** Both are a touch or the Home button at Home a moment before ([HomeActivity]). */
  @Test fun theToolRailAndTheHomeButtonAreAPerson() = device.use {
    for (ms in listOf(0L, 400L, PersonHere.JUST_NOW_MS)) {
      listening(); PersonHere.touched(touchMs)
      pageGoes(ms); pass(60_000L)
      assertEquals("$ms ms after the tap", emptyList<Long>(), heard)
      assertEquals("the row still says it", IntercomNight.LISTENING_STOPPED, (asking.value as Status.Ended).why)
    }
  }

  @Test fun aTouchLongAgoIsNobodyLeaving() = device.use {
    listening(); PersonHere.touched(touchMs)
    pageGoes(PersonHere.JUST_NOW_MS + 1); pass(1_000L)
    assertEquals(listOf(0L), heard)
  }

  @Test fun aCallIsToldAlthoughSomebodyHasJustTouchedTheScreen() = device.use {
    listening(); PersonHere.touched(touchMs); ring(silent = true)
    pageGoes(); pass(1_000L)
    assertEquals(listOf(0L), heard)
  }

  @Test fun listeningAgainMakesThePingsUntrue() = device.use {
    listening(); ring(silent = false)
    pageGoes(); sound.cancel(); pass(60_000L)
    assertEquals(emptyList<Long>(), heard)
  }

  /** Home needs a running Android: that it reports touches, keys and the Home button is read from the source. */
  @Test fun homeReportsThePerson() {
    val home = listOf("src/main/java", "app/src/main/java").map { File(it, "com/immortal/launcher/HomeActivity.kt") }
        .first { it.exists() }.readText()
    fun body(name: String) = home.substringAfter("override fun $name(").substringBefore("\n  }\n")
    for (name in listOf("dispatchTouchEvent", "dispatchKeyEvent")) assertTrue(name, "PersonHere.touched()" in body(name))
    assertTrue("CATEGORY_HOME)) PersonHere.touched()" in body("onNewIntent"))
    assertTrue("it also comes when a call opens", "PersonHere" !in body("onUserInteraction"))
  }
}
