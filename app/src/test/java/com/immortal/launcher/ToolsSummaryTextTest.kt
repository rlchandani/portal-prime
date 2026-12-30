package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The live second line of each Tools library card (owner-approved 2026-12-04). */
class ToolsSummaryTextTest {
  private val now = 1_800_000_000_000L

  @Test fun timersReadyOrCountWithAnEndTimeThatNeverGoesStale() {
    assertEquals("Ready when you are", ToolsSummaryText.timers(0, null, now))
    val s = ToolsSummaryText.timers(2, now + 4 * 60_000, now)
    assertTrue(s, s.startsWith("2 running · next ends "))
  }

  @Test fun remindersLeadWithOverdueThenToday() {
    assertEquals("Nothing to remind", ToolsSummaryText.reminders(emptyList(), now))
    assertEquals("2 overdue", ToolsSummaryText.reminders(listOf(now - 1, now - 60_000, now + 60_000), now))
    assertEquals("3 saved", ToolsSummaryText.reminders(listOf(null, null, now + 30L * 86_400_000), now))
  }

  @Test fun countdownsNameTheNextDate() {
    assertEquals("Add a date", ToolsSummaryText.countdown(null, null))
    assertEquals("Dentist is today", ToolsSummaryText.countdown("Dentist", 0))
    assertEquals("Dentist tomorrow", ToolsSummaryText.countdown("Dentist", 1))
    assertEquals("Dentist in 3 days", ToolsSummaryText.countdown("Dentist", 3))
  }

  @Test fun lampCamerasAndPortals() {
    assertEquals("90% · warm", ToolsSummaryText.lamp(ApprovedLampState()))
    // Rounded like the percentage in the controls, for typed values and for a slider between two of them.
    for (percent in 5..100)
      assertEquals("$percent% · cool", ToolsSummaryText.lamp(ApprovedLampState(brightness = percent / 100f, warmth = 0f)))
    assertEquals("73% · warm", ToolsSummaryText.lamp(ApprovedLampState(brightness = .729f)))
    assertEquals("Red night light", ToolsSummaryText.lamp(ApprovedLampState(red = true)))
    assertEquals("No cameras yet", ToolsSummaryText.cameras(0))
    assertEquals("2 cameras", ToolsSummaryText.cameras(2))
    assertEquals("No Portals online", ToolsSummaryText.portalsNearby(0))
    assertEquals("1 Portal nearby", ToolsSummaryText.portalsNearby(1))
    assertEquals("2 Portals nearby", ToolsSummaryText.portalsNearby(2))
  }

  @Test fun issPrefersTheNextVisiblePass() {
    assertEquals("See when it flies over", ToolsSummaryText.iss(emptyList()))
  }

  @Test fun speedShowsTheLastCompletedTestOrNotRunYet() {
    fun saved(down: Double, up: Double) = SavedSpeedTest(SpeedTestValues(12.0, 1.0, down, up), now)
    assertEquals("Not run yet", ToolsSummaryText.speed(null, now))
    assertEquals("Last: 212 down · 18 up Mbps", ToolsSummaryText.speed(saved(212.4, 17.6), now))
    assertEquals("Last: 4.2 down · 0.8 up Mbps", ToolsSummaryText.speed(saved(4.24, 0.81), now))
  }

  @Test fun speedFromAnotherDaySaysSo() {
    fun saved(at: Long) = SavedSpeedTest(SpeedTestValues(12.0, 1.0, 212.4, 17.6), at)
    val day = 86_400_000L
    assertEquals("Yesterday: 212 down · 18 up Mbps", ToolsSummaryText.speed(saved(now - day), now))
    assertTrue(ToolsSummaryText.speed(saved(now - 40 * day), now).startsWith("Dec "))
    assertEquals("Earlier: 212 down · 18 up Mbps", ToolsSummaryText.speed(saved(now + 3 * day), now))
  }

  @Test fun aDotOnlyWhereAGlanceMatters() {
    assertTrue(ToolsSummaryText.tone("2 overdue") != null)
    assertTrue(ToolsSummaryText.tone("1 running · next ends 8:15 PM") != null)
    assertNull(ToolsSummaryText.tone("Off"))
    assertEquals("Northern lights forecast", ToolsSummaryText.aurora(null))
  }
}
