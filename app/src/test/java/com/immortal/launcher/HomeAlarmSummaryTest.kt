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

  private fun snooze(id: Int, inMinutes: Int) = AlarmLedger.Snooze(id, "Alarm", 9, now + inMinutes * 60_000L, 0L, 0L, 1)

  @Test fun theSwitchBelongsToTheAlarmThatIsShown() {
    val seven = main(cfg(true, 7, 0))
    val early = jarvis(1, cfg(true, 6, 30, "Gym"))
    assertEquals(early to true, shown(listOf(seven, early)).let { it.alarm to it.on })
    assertEquals("the main one is off", early to true, shown(listOf(main(cfg(false, 7, 0)), early)).let { it.alarm to it.on })
    val late = jarvis(1, cfg(true, 8, 0, "Gym"))
    assertEquals(seven to true, shown(listOf(seven, late)).let { it.alarm to it.on })
    assertEquals("at the same time", seven, shown(listOf(seven, jarvis(1, cfg(true, 7, 0, "Gym")))).alarm)
    val off = main(cfg(false, 7, 0))
    assertEquals("none is on", off to false, shown(listOf(off, jarvis(1, cfg(false, 6, 0)))).let { it.alarm to it.on })
  }

  @Test fun turnedOffItStaysSoTheTouchCanBeTakenBack() {
    val seven = main(cfg(true, 7, 0))
    val off = jarvis(1, cfg(false, 6, 30, "Gym"))
    val held = HomeAlarmSummary.shown(upcoming(listOf(seven, off)), now, touched = off)
    assertEquals(off to false, held.alarm to held.on)
    assertEquals("Gym · off. Next alarm in 2 hr 0 min", HomeAlarmSummary.caption(held))
    val snoozed = HomeAlarmSummary.shown(upcoming(listOf(seven, off)), now, listOf(snooze(0, 5)), touched = off)
    assertEquals("a snooze rings too", "Gym · off. Next alarm in 0 hr 5 min", HomeAlarmSummary.caption(snoozed))
    val alone = HomeAlarmSummary.shown(upcoming(listOf(main(cfg(false, 7, 0)), off)), now, touched = off)
    assertEquals(off to "No alarm set", alone.alarm to HomeAlarmSummary.caption(alone))
  }

  @Test fun changedElsewhereItIsNotHeldAnyMore() {
    val seven = main(cfg(true, 7, 0))
    val off = jarvis(1, cfg(false, 6, 30, "Gym"))
    for (now1 in listOf(cfg(false, 9, 0, "Gym"), cfg(true, 9, 0, "Gym")))
      assertEquals(seven, HomeAlarmSummary.shown(upcoming(listOf(seven, jarvis(1, now1))), now, touched = off).alarm)
    assertEquals("removed", seven, HomeAlarmSummary.shown(upcoming(listOf(seven)), now, touched = off).alarm)
    val on = jarvis(1, cfg(true, 6, 30, "Gym"))
    assertEquals("on again", on to true, HomeAlarmSummary.shown(upcoming(listOf(seven, on)), now, touched = off).let { it.alarm to it.on })
  }

  @Test fun whileItIsBeingSavedTheCardDoesNotMove() {
    val seven = main(cfg(true, 7, 0))
    val off = jarvis(1, cfg(false, 6, 30, "Gym"))
    val saved = upcoming(listOf(seven, jarvis(1, cfg(true, 6, 30, "Gym"))))
    val shown = HomeAlarmSummary.shown(saved, now, touched = off, saving = true)
    assertEquals(off to false, shown.alarm to shown.on)
  }

  /** "Snoozed until …" stands on the card, so its switch must be that alarm's, also when a one-time alarm is off by now. */
  @Test fun aSnoozedAlarmGoesFirstAndItsSwitchIsOn() {
    val rang = main(cfg(false, 4, 55))
    val gym = jarvis(1, cfg(true, 6, 0, "Gym"))
    val shown = HomeAlarmSummary.shown(upcoming(listOf(rang, gym)), now, listOf(snooze(0, 4)))
    assertEquals(rang to true, shown.alarm to shown.on)
    assertEquals("its alarm is gone", gym, HomeAlarmSummary.shown(upcoming(listOf(rang, gym)), now, listOf(snooze(3, 4))).alarm)
    val off = HomeAlarmSummary.shown(upcoming(listOf(rang, gym)), now, listOf(snooze(0, 4)), touched = rang)
    assertEquals("turned off", rang to false, off.alarm to off.on)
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
