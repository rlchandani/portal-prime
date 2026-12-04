package com.immortal.launcher

import java.time.ZonedDateTime
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

/** The Calls widget's missed-call and message times follow Display › Time format. */
class CallsHomeTimeTest {
  private val utc = TimeZone.getTimeZone("UTC")
  private val at = ZonedDateTime.parse("2026-12-04T14:05:00Z").toInstant().toEpochMilli()

  @Test fun twentyFourHourSetting() {
    assertEquals("14:05", CallsHomeLayout.shortTime(at, use24 = true, timeZone = utc, locale = Locale.US))
  }

  @Test fun twelveHourSetting() {
    assertEquals("2:05 PM", CallsHomeLayout.shortTime(at, use24 = false, timeZone = utc, locale = Locale.US))
  }
}
