/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.Intent
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito

/** "Preview (1-min ramp)" is a look at the light, not a wake-up. */
class SunrisePreviewTest {
  private val fullMs = SunrisePreview.RAMP_MINUTES * 60_000L

  @Before @After fun quiet() { WakeLightState.ended(); AlarmRinging.dismissForTest() }

  @Test fun aPreviewIsNeverTheRealLight() {
    val preview = SunrisePreview.started(chime = true, now = MonotonicMs.now())
    assertTrue(preview.on(waking = false))
    assertNull(WakeLightState.current())
    assertNull("Home doesn't bring it back", ScreenOwner.interrupting())
  }

  @Test fun itClosesShortlyAfterFullBrightness() {
    val preview = SunrisePreview.started(chime = false, now = 1_000L)
    assertEquals(1f, WakeLightState.progress(preview.light, 1_000L + fullMs), 0f)
    assertTrue(preview.on(waking = false, now = 1_000L + fullMs))
    assertFalse(preview.on(waking = false, now = 1_000L + fullMs + SunrisePreview.HOLD_MS))
    assertTrue(SunrisePreview.HOLD_MS <= 10_000L)
  }

  @Test fun aRealWakeUpEndsThePreviewAndKeepsItsOwnRampAndChime() {
    val preview = SunrisePreview.started(chime = true, now = 0L)
    assertTrue(preview.takeChime(0.9f))
    val real = WakeLightState.started(20, chime = true)
    assertFalse(preview.on(waking = ScreenOwner.waking() != null, now = 1L))
    assertEquals(real, WakeLightState.current())
    val other = SunrisePreview.started(chime = true, now = 0L)
    assertTrue(other.takeChime(0.9f))
    assertTrue("the real chime still plays", WakeLightState.takeChime(real, 0.9f))
    assertNotNull(WakeLightState.current())
  }

  @Test fun turningThePortalNeitherRestartsTheRampNorRepeatsTheChime() {
    val first = SunrisePreview.started(chime = true, now = 0L)
    assertFalse(first.takeChime(0.5f))
    assertTrue(first.takeChime(0.9f))
    val rebuilt = SunrisePreview(WakeLightState.Light(SunrisePreview.RAMP_MINUTES, true, first.light.sinceMs), first.chimed)
    assertEquals(0.5f, WakeLightState.progress(rebuilt.light, fullMs / 2), 0.001f)
    assertFalse(rebuilt.takeChime(1f))
    assertFalse("the chime is off", SunrisePreview.started(chime = false, now = 0L).takeChime(1f))
  }

  @Test fun onlyTheSettingsPageAsksForAPreview() {
    val context = Mockito.mock(Context::class.java)
    Mockito.mockConstruction(Intent::class.java, Mockito.withSettings().defaultAnswer(Mockito.RETURNS_SELF)).use {
      val preview = WakeLightActivity.previewIntent(context, chime = false)
      Mockito.verify(preview).putExtra(WakeLightActivity.EXTRA_PREVIEW, true)
      Mockito.verify(preview).putExtra(WakeLightActivity.EXTRA_CHIME, false)
      val real = WakeLightActivity.intent(context, WakeLightState.Light(20, true, 0L))
      Mockito.verify(real, Mockito.never()).putExtra(Mockito.eq(WakeLightActivity.EXTRA_PREVIEW), Mockito.anyBoolean())
    }
  }

  /** The screen itself needs a Portal; this pins that a preview's paths stay clear of the real light's. */
  @Test fun thePreviewScreenOnlyEverClosesItself() {
    val source = File("src/main/java/com/immortal/launcher/WakeLightActivity.kt").readText()
    val open = source.substringAfter("private fun openPreview(").substringBefore("override fun onSaveInstanceState(")
    listOf("onDismiss = { finish() }", "onRunOut = { finish() }").forEach { assertTrue(it, it in open) }
    listOf("WakeLightState.started", "WakeLightState.ended", "MissedAlarms", "BriefingLauncher", "SunriseReceiver",
        "ownerEnded").forEach { assertFalse(it, it in open) }
    assertTrue("if (preview != null && !isChangingConfigurations) finish()" in source)
    assertTrue("WakeLightActivity.previewIntent(" in File("src/main/java/com/immortal/launcher/SunriseSettingsActivity.kt").readText())
  }
}
