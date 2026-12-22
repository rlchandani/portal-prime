/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.view.Window
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

class HomeEditSessionTest {
  private val idle = HomeEditSession.IDLE_MS
  private val step = HomeEditSession.STEP_MS

  @Test fun customizeClosesAfterFiveUntouchedMinutes() {
    HomeEditSession.touched(1_000)
    assertEquals(step, HomeEditSession.nextCheckMs(1_000, homeInFront = true))
    assertEquals(10L, HomeEditSession.nextCheckMs(1_000 + idle - 10, homeInFront = true))
    assertNull(HomeEditSession.nextCheckMs(1_000 + idle, homeInFront = true))
  }

  @Test fun aTouchStartsTheCountAgain() {
    HomeEditSession.touched(0)
    HomeEditSession.touched(idle - 1)
    assertEquals(step, HomeEditSession.nextCheckMs(idle, homeInFront = true))
    assertNull(HomeEditSession.nextCheckMs(2 * idle - 1, homeInFront = true))
  }

  @Test fun timeInAWidgetsSetupScreenIsNotIdle() {
    HomeEditSession.touched(0)
    assertEquals(step, HomeEditSession.nextCheckMs(idle + 5, homeInFront = false))
    assertEquals("counted from the last look at the setup screen", step, HomeEditSession.nextCheckMs(idle + 10, homeInFront = true))
    assertNull(HomeEditSession.nextCheckMs(2 * idle + 5, homeInFront = true))
  }

  @Test fun aDialogsTouchesKeysAndHoverAreReportedAndPassedOn() {
    val dialog = Mockito.mock(Window.Callback::class.java)
    Mockito.`when`(dialog.dispatchTouchEvent(null)).thenReturn(true)
    var reported = 0
    val callback = HomeDialogTouches(dialog) { reported++ }
    assertTrue("the dialog's own answer", callback.dispatchTouchEvent(null))
    callback.dispatchKeyEvent(null); callback.dispatchGenericMotionEvent(null)
    assertEquals(3, reported)
    callback.onWindowFocusChanged(true)
    assertEquals("not a touch", 3, reported)
    Mockito.verify(dialog).dispatchTouchEvent(null)
    Mockito.verify(dialog).dispatchKeyEvent(null)
    Mockito.verify(dialog).dispatchGenericMotionEvent(null)
    Mockito.verify(dialog).onWindowFocusChanged(true)
  }

  /** A dialog that forgets this would time out while somebody is using it. */
  @Test fun everyDialogCustomizeOpensReportsItsTouches() {
    val root = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher")).first { it.exists() }
    val silent = listOf("HomeDialogs.kt", "HomeWidgetAddFlow.kt", "ApprovedHomeWidgetLibrary.kt").filter { name ->
      val text = File(root, name).readText()
      Regex("""\bDialog\(\s*onDismissRequest""").findAll(text).count() != Regex("""\n\s+ReportHomeDialogTouches\(\)""").findAll(text).count()
    }
    assertEquals(emptyList<String>(), silent)
  }

  @Test fun everyPhotoFrameIsAnnounced() {
    val before = HomeEditSession.framesShown.value
    HomeEditSession.frameShown()
    assertNotEquals(before, HomeEditSession.framesShown.value)
  }
}
