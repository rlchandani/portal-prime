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

  @Test fun blankLabelReadsAlarmNotWeekdays() {
    val shown = HomeAlarmSummary.shown(listOf(main(cfg(true, 7, 5, label = ""))), now, utc)
    assertEquals("Alarm · in 2 hr 5 min", HomeAlarmSummary.caption(shown))
  }

  @Test fun namedMainAlarmKeepsItsLabel() {
    val shown = HomeAlarmSummary.shown(listOf(main(cfg(true, 6, 0, "Wake up"))), now, utc)
    assertEquals("Wake up · in 1 hr 0 min", HomeAlarmSummary.caption(shown))
  }

  @Test fun armedJarvisAlarmShowsWhileTheMainOneIsOff() {
    val alarms = listOf(main(cfg(false, 7, 0)), jarvis(1, cfg(true, 6, 30, "Gym")))
    val shown = HomeAlarmSummary.shown(alarms, now, utc)
    assertEquals(6, shown.config.hour)
    assertEquals(30, shown.config.minute)
    assertEquals("Gym · in 1 hr 30 min", HomeAlarmSummary.caption(shown))
  }

  @Test fun soonestArmedAlarmWins() {
    val alarms = listOf(main(cfg(true, 8, 0, "Main")), jarvis(2, cfg(true, 5, 30, "Early")), jarvis(3, cfg(true, 6, 0, "Later")))
    assertEquals("Early", HomeAlarmSummary.shown(alarms, now, utc).config.label)
  }

  @Test fun nothingArmedShowsTheMainAlarmAsNotSet() {
    val alarms = listOf(main(cfg(false, 7, 0)), jarvis(1, cfg(false, 6, 0, "Gym")))
    val shown = HomeAlarmSummary.shown(alarms, now, utc)
    assertEquals(7, shown.config.hour)
    assertEquals("No alarm set", HomeAlarmSummary.caption(shown))
  }

  @Test fun soonestReturnsTheTriggerToo() {
    val alarms = listOf(main(cfg(false, 7, 0)), jarvis(1, cfg(true, 6, 0, "Gym")))
    val (config, at) = HomeAlarmSummary.soonest(alarms, now, utc)!!
    assertEquals("Gym", config.label)
    assertEquals(now + 60 * 60_000L, at)
  }

  @Test fun labelFallsBackToAlarm() {
    assertEquals("Alarm", HomeAlarmSummary.label(cfg(true, 1, 0, label = "  ")))
    assertEquals("Nap", HomeAlarmSummary.label(cfg(true, 1, 0, label = "Nap")))
  }
}
