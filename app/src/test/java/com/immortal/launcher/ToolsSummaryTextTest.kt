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
    assertEquals("Not run yet", ToolsSummaryText.speed(null))
    assertEquals("Last: 212 down · 18 up Mbps", ToolsSummaryText.speed(ToolsSpeedCache.Last(212.4, 17.6)))
    assertEquals("Last: 4.2 down · 0.8 up Mbps", ToolsSummaryText.speed(ToolsSpeedCache.Last(4.24, 0.81)))
  }

  @Test fun aDotOnlyWhereAGlanceMatters() {
    assertTrue(ToolsSummaryText.tone("2 overdue") != null)
    assertTrue(ToolsSummaryText.tone("1 running · next ends 8:15 PM") != null)
    assertNull(ToolsSummaryText.tone("Off"))
    assertEquals("Northern lights forecast", ToolsSummaryText.aurora(null))
  }
}
