package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The live second line of each Tools library card (owner-approved 2026-12-04). */
class ToolsSummaryTextTest {
  private val now = 1_800_000_000_000L

  @Test fun timersReadyOrCountWithAnEndTimeThatNeverGoesStale() {
    assertEquals("Ready when you are", ToolsSummaryText.timers(0, null, paused = 0, use24 = false))
    val s = ToolsSummaryText.timers(2, now + 4 * 60_000, paused = 0, use24 = false)
    assertTrue(s, s.startsWith("2 running · next ends "))
  }

  private fun shared(id: String, endsIn: Long) =
      requireNotNull(SharedTimerOps.create(id, "Tea", "Kitchen", "p1", endsIn, now, "p1"))
  private fun paused(id: String) = requireNotNull(SharedTimerOps.pause(shared(id, 60_000), now, "p1"))
  private fun armed(id: String, endsIn: Long) = TimerConfig.Timer(id, "Tea", endsIn, now + endsIn)
  private fun ends(at: Long, use24: Boolean) = HouseholdClock.time(at, use24)

  @Test fun aPausedTimerIsNotReadyWhenYouAre() {
    assertEquals("1 paused", ToolsSummaryText.timers(emptyList(), listOf(paused("a")), now, use24 = false))
    assertEquals("2 paused", ToolsSummaryText.timers(emptyList(), listOf(paused("a"), paused("b")), now, use24 = true))
    assertNull("nothing counts down, so no dot", ToolsSummaryText.tone("1 paused"))
  }

  @Test fun aRunningTimerLeadsAndIsCountedOnceThoughArmedHereToo() {
    val oven = shared("a", 120_000)
    assertEquals("1 running · next ends ${ends(now + 120_000, false)}",
        ToolsSummaryText.timers(listOf(armed("a", 120_000)), listOf(oven), now, use24 = false))
    assertEquals("2 running · next ends ${ends(now + 60_000, true)}",
        ToolsSummaryText.timers(listOf(armed("old", 60_000)), listOf(oven), now, use24 = true))
  }

  @Test fun runningAndPausedTimersAreBothCountedWithoutAnEndTime() {
    val s = ToolsSummaryText.timers(listOf(armed("a", 120_000)), listOf(shared("a", 120_000), paused("b"), paused("c")), now, use24 = false)
    assertEquals("1 running · 2 paused", s)
    assertTrue("the running one keeps its dot", ToolsSummaryText.tone(s) != null)
  }

  @Test fun aFinishedTimerAndAStaleAlarmDoNotCount() {
    val cancelled = requireNotNull(SharedTimerOps.cancel(shared("a", 60_000), now, "p1"))
    assertEquals("Ready when you are", ToolsSummaryText.timers(listOf(armed("a", 60_000)), listOf(cancelled), now, use24 = false))
    assertEquals("1 paused", ToolsSummaryText.timers(listOf(armed("b", 60_000)), listOf(paused("b")), now, use24 = false))
    assertEquals("Ready when you are", ToolsSummaryText.timers(emptyList(), listOf(shared("c", 60_000)), now + 60_000, use24 = false))
  }

  @Test fun theIssCardFollowsTheClockFormat() {
    val pass = IssPasses.Pass(now, now + 300_000, now + 600_000, maxElevationDeg = 60, startDir = "W", peakDir = "N", endDir = "E",
        visible = true)
    for (use24 in listOf(true, false)) {
      assertEquals("Next visible: ${HouseholdClock.dayAndTime(now, use24)}", ToolsSummaryText.iss(listOf(pass), use24))
    }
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
    assertEquals("See when it flies over", ToolsSummaryText.iss(emptyList(), use24 = false))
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
