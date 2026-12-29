package com.immortal.launcher

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

/** The Home Alarm widget shows the soonest armed alarm, main or Jarvis-added, like Today does. */
class HomeAlarmSummaryTest {
  private val utc = TimeZone.getTimeZone("UTC")
  // 2026-12-04 05:00 UTC (a Friday)
  private val now = Calendar.getInstance(utc).apply { clear(); set(2026, Calendar.DECEMBER, 4, 5, 0) }.timeInMillis

  private fun cfg(on: Boolean, h: Int, m: Int, label: String = "Alarm") = AlarmConfig.Config(on, h, m, label, emptySet())
  private fun main(c: AlarmConfig.Config) = MoreAlarms.Alarm(MoreAlarms.MAIN_ID, c)
  private fun jarvis(id: Int, c: AlarmConfig.Config) = MoreAlarms.Alarm(id, c)

  private fun upcoming(alarms: List<MoreAlarms.Alarm>) = alarms.map { AlarmSkip.plain(it, now, utc) }
  private fun shown(alarms: List<MoreAlarms.Alarm>) = HomeAlarmSummary.shown(upcoming(alarms), now)

  @Test fun blankLabelReadsAlarmNotWeekdays() {
    val shown = shown(listOf(main(cfg(true, 7, 5, label = ""))))
    assertEquals("Alarm · in 2 hr 5 min", HomeAlarmSummary.caption(shown))
  }

  @Test fun namedMainAlarmKeepsItsLabel() {
    val shown = shown(listOf(main(cfg(true, 6, 0, "Wake up"))))
    assertEquals("Wake up · in 1 hr 0 min", HomeAlarmSummary.caption(shown))
  }

  @Test fun armedJarvisAlarmShowsWhileTheMainOneIsOff() {
    val alarms = listOf(main(cfg(false, 7, 0)), jarvis(1, cfg(true, 6, 30, "Gym")))
    val shown = shown(alarms)
    assertEquals(6, shown.config.hour)
    assertEquals(30, shown.config.minute)
    assertEquals("Gym · in 1 hr 30 min", HomeAlarmSummary.caption(shown))
  }

  @Test fun soonestArmedAlarmWins() {
    val alarms = listOf(main(cfg(true, 8, 0, "Main")), jarvis(2, cfg(true, 5, 30, "Early")), jarvis(3, cfg(true, 6, 0, "Later")))
    assertEquals("Early", shown(alarms).config.label)
  }

  @Test fun nothingArmedShowsTheMainAlarmAsNotSet() {
    val alarms = listOf(main(cfg(false, 7, 0)), jarvis(1, cfg(false, 6, 0, "Gym")))
    val shown = shown(alarms)
    assertEquals(7, shown.config.hour)
    assertEquals("No alarm set", HomeAlarmSummary.caption(shown))
  }

  @Test fun soonestReturnsTheTriggerToo() {
    val alarms = listOf(main(cfg(false, 7, 0)), jarvis(1, cfg(true, 6, 0, "Gym")))
    val (config, at) = HomeAlarmSummary.soonest(upcoming(alarms))!!
    assertEquals("Gym", config.label)
    assertEquals(now + 60 * 60_000L, at)
  }

  @Test fun labelFallsBackToAlarm() {
    assertEquals("Alarm", HomeAlarmSummary.label(cfg(true, 1, 0, label = "  ")))
    assertEquals("Nap", HomeAlarmSummary.label(cfg(true, 1, 0, label = "Nap")))
  }

  @Test fun aSkippedRingLetsTheNextAlarmGoFirst() {
    val hour = 60 * 60_000L
    val skipping = AlarmSkip.Upcoming(main(cfg(true, 6, 0, "Work")), skippedMs = now + hour, nextMs = now + 25 * hour)
    val gym = AlarmSkip.plain(jarvis(1, cfg(true, 9, 0, "Gym")), now, utc)
    assertEquals("Gym · in 4 hr 0 min", HomeAlarmSummary.caption(HomeAlarmSummary.shown(listOf(skipping, gym), now)))
    assertEquals("Work · in 25 hr 0 min", HomeAlarmSummary.caption(HomeAlarmSummary.shown(listOf(skipping), now)))
  }
}
