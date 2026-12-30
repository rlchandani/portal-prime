/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock

/** Two lamp screens can be open on top of each other: the last change made by hand wins on both. */
class LampKeepTest {
  private var stored = ApprovedLampState(brightness = .9f)
  private var saves = 0
  private val owner = mock(LifecycleOwner::class.java)

  private fun screen() = LampKeep(load = { stored }, save = { stored = it; saves++ })
  private fun LampKeep.pause() = onStateChanged(owner, Lifecycle.Event.ON_PAUSE)
  private fun LampKeep.resume() = onStateChanged(owner, Lifecycle.Event.ON_RESUME)
  private fun LampKeep.slideTo(brightness: Float) = change(state.copy(brightness = brightness))

  @Test fun aSlideIsSavedOnceOnRelease() {
    val lamp = screen()
    for (step in listOf(.8f, .6f, .3f)) lamp.slideTo(step)
    assertEquals(0, saves)
    lamp.finishChange()
    lamp.finishChange()
    assertEquals(1, saves)
    assertEquals(.3f, stored.brightness, 0f)
  }

  @Test fun anOpenDisplayTakesOverWhatTheControlsOnTopOfItSet() {
    val display = screen()
    display.resume()
    display.pause()
    val controls = screen()
    controls.resume()
    controls.slideTo(.3f)
    controls.finishChange()
    controls.pause()
    display.resume()
    assertEquals(.3f, display.state.brightness, 0f)
    display.pause() // Back
    display.finishChange()
    assertEquals(.3f, stored.brightness, 0f)
    assertEquals(1, saves)
  }

  @Test fun aSlideCutOffByAnotherScreenIsSavedBeforeThatScreenReads() {
    val display = screen()
    display.slideTo(.4f)
    display.pause()
    assertEquals(.4f, screen().state.brightness, 0f)
  }

  @Test fun pausingAndResumingWithoutAChangeNeverSaves() {
    val lamp = screen()
    repeat(3) { lamp.pause(); lamp.resume() }
    assertEquals(0, saves)
  }

  @Test fun everyLampScreenAndSliderIsWired() {
    val activity = source("LampActivity.kt")
    val tools = source("ApprovedToolsHome.kt")
    val store = source("LampStore.kt")
    // The display follows its Activity; both controls follow theirs through rememberLampKeep.
    assertCount(1, "lifecycle.addObserver(lamp)", activity)
    assertCount(1, "owner.lifecycle.addObserver(lamp)", store)
    assertCount(1, "rememberLampKeep()", activity)
    assertCount(1, "rememberLampKeep()", tools)
    // Release saves: the display and both controls hand it down, and every slider reports it.
    assertCount(2, "onChangeFinished = lamp::finishChange", activity)
    assertCount(1, "onChangeFinished = lamp::finishChange", tools)
    for (text in listOf(activity, tools)) {
      assertCount(1, " Slider(value", text)
      assertCount(1, "onValueChangeFinished = onChangeFinished", text)
      // A slider that goes away in the middle of a slide saves too.
      assertCount(1, "FinishLampChangeOnLeave(onChangeFinished)", text)
    }
    assertCount(1, "onDispose { finish() }", store)
  }

  private fun assertCount(expected: Int, text: String, source: String) =
      assertEquals(text, expected, source.split(text).size - 1)

  private fun source(name: String): String =
      listOf("src/main/java", "app/src/main/java").map { File("$it/com/immortal/launcher/$name") }
          .first { it.exists() }.readText()
}
