package com.immortal.launcher.jarvis.wake

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mute Hey Jarvis on this Portal (owner request 2026-12-04): a timed mute that ends by itself. */
class WakeMuteTest {
  private val zone = TimeZone.getTimeZone("America/Los_Angeles")
  private fun at(h: Int, m: Int): Long = Calendar.getInstance(zone).apply {
    set(2026, Calendar.DECEMBER, 4, h, m, 0); set(Calendar.MILLISECOND, 0)
  }.timeInMillis

  @Test fun anHourIsAnHour() {
    assertEquals(at(11, 42), WakeMute.until(WakeMute.Choice.HOUR, at(10, 42), zone))
  }

  @Test fun untilMorningMeansTheNextSevenAm() {
    val evening = WakeMute.until(WakeMute.Choice.MORNING, at(21, 0), zone)
    assertEquals(at(7, 0) + 24 * 3_600_000L, evening)
    assertEquals(at(7, 0), WakeMute.until(WakeMute.Choice.MORNING, at(2, 30), zone))
    // At or after 7:00 it's the next day's 7:00, never "now".
    assertEquals(at(7, 0) + 24 * 3_600_000L, WakeMute.until(WakeMute.Choice.MORNING, at(7, 0), zone))
  }

  @Test fun untilTurnedOnNeverEndsByItself() {
    val forever = WakeMute.until(WakeMute.Choice.UNTIL_ON, at(10, 0), zone)
    assertTrue(WakeMute.isMuted(forever, at(10, 0) + 365L * 86_400_000))
  }

  @Test fun theMuteEndsExactlyAtItsTime() {
    val until = at(11, 42)
    assertTrue(WakeMute.isMuted(until, at(11, 41)))
    assertFalse(WakeMute.isMuted(until, until))
    assertFalse(WakeMute.isMuted(0L, at(10, 0)))
  }

  @Test fun theLabelSaysWhenItComesBack() {
    assertEquals("Listening for Hey Jarvis", WakeMute.label(0L, at(10, 0), zone, use24 = false))
    assertEquals("Muted until 11:42 AM", WakeMute.label(at(11, 42), at(10, 42), zone, use24 = false))
    assertEquals("Muted until 07:00 tomorrow", WakeMute.label(at(7, 0) + 86_400_000L, at(21, 0), zone, use24 = true))
    assertEquals("Muted until you turn it on", WakeMute.label(Long.MAX_VALUE, at(10, 0), zone, use24 = false))
  }
}
