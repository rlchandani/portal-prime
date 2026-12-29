/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.Instant
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Old crypto prices always say when they are from, and the line never costs the card its last price. */
class CryptoPriceAgeTest {
  private companion object {
    const val MINUTE = 60_000L
    const val HOUR = 60 * MINUTE
    const val DAY = 24 * HOUR
    val BTC = CryptoFeed.Quote("bitcoin", "BTC", 43000.0, 1.5)
    val ETH = CryptoFeed.Quote("ethereum", "ETH", 2300.0, -0.5)
    val UTC: TimeZone = TimeZone.getTimeZone("UTC")
  }

  private fun ms(at: String) = Instant.parse(at).toEpochMilli()

  private fun loaded(atMs: Long?, failed: Boolean) = CryptoLoad.Loaded(listOf(BTC, ETH), atMs, failed)

  private fun time(load: CryptoLoad, nowMs: Long, use24: Boolean = true) =
      CryptoWidgetStatus.timeText(load, nowMs, use24, UTC, Locale.US)

  private fun failedTime(read: String, now: String, use24: Boolean = true) =
      time(loaded(ms(read), failed = true), ms(now), use24)

  // --- the time ---

  @Test fun freshPricesShowNoTime() {
    val load = loaded(DAY, failed = false)
    assertNull(time(load, DAY))
    assertNull("saved prices of 5 minutes, then the ordinary 30-minute wait", time(load, DAY + 35 * MINUTE))
  }

  @Test fun aFailedRefreshShowsTheTimeOfThePrices() {
    assertEquals("As of 9:41 AM", failedTime("2026-12-28T09:41:00Z", "2026-12-28T10:30:00Z", use24 = false))
    assertEquals("As of 09:41", failedTime("2026-12-28T09:41:00Z", "2026-12-28T10:30:00Z"))
  }

  @Test fun pricesFromYesterdayNameTheDay() {
    assertEquals("As of Mon 9:41 PM", failedTime("2026-12-28T21:41:00Z", "2026-12-29T00:01:00Z", use24 = false))
    assertEquals("As of Mon 21:41", failedTime("2026-12-28T21:41:00Z", "2026-12-29T00:01:00Z"))
  }

  @Test fun pricesOfAWeekAgoNameTheDateBecauseAWeekdayCouldBeThisOne() {
    assertEquals("As of Dec 21, 21:41", failedTime("2026-12-21T21:41:00Z", "2026-12-28T22:00:00Z"))
    assertEquals("As of Dec 21, 9:41 PM", failedTime("2026-12-21T21:41:00Z", "2026-12-28T22:00:00Z", use24 = false))
  }

  @Test fun overduePricesShowTheirTimeBeforeAnyRequest() {
    assertEquals("As of 00:00", time(loaded(DAY, failed = false), DAY + 9 * HOUR))
  }

  @Test fun aClockSetBackNeverGivesATimeInTheFuture() {
    assertEquals("As of earlier", failedTime("2026-12-28T21:41:00Z", "2026-12-28T09:00:00Z"))
    assertEquals("also before the next request", "As of earlier", time(loaded(DAY, failed = false), DAY - 2 * HOUR))
    assertNull("a correction of seconds is no old price", time(loaded(DAY, failed = false), DAY - 5_000L))
  }

  @Test fun failedPricesWithoutASavedTimeStillSayTheyAreOld() {
    assertEquals("As of earlier", time(loaded(null, failed = true), DAY))
  }

  @Test fun backOnlineClearsTheLine() {
    assertNotNull(time(loaded(DAY, failed = true), DAY + HOUR))
    assertNull(time(loaded(DAY + HOUR, failed = false), DAY + HOUR))
  }

  @Test fun withoutPricesThereIsNoTime() {
    assertNull(time(CryptoLoad.Loading, DAY))
    assertNull(time(CryptoLoad.Failed, DAY))
    assertNull(time(CryptoLoad.Loaded(emptyList(), DAY, failed = true), 2 * DAY))
  }

  // --- drawing it again while nothing is read ---

  @Test fun theCardIsDrawnAgainUntilOverduePricesShowTheirTime() {
    val load = loaded(DAY, failed = false)
    var now = DAY
    var drawings = 0
    while (time(load, now) == null && drawings < 10) {
      now += CryptoWidgetStatus.redrawInMs(load, now, UTC)!!
      drawings++
    }
    assertEquals(DAY + 36 * MINUTE + 1, now)
  }

  @Test fun oldPricesAreDrawnAgainWhenANewDayBegins() {
    val load = loaded(9 * HOUR, failed = true)
    assertEquals(2 * MINUTE, CryptoWidgetStatus.redrawInMs(load, DAY - 2 * MINUTE, UTC))
    assertEquals("a set clock is noticed", 15 * MINUTE, CryptoWidgetStatus.redrawInMs(load, 10 * HOUR, UTC))
    assertNull(CryptoWidgetStatus.redrawInMs(CryptoLoad.Failed, DAY, UTC))
  }

  // --- the line beside learned coins ---

  @Test fun besideLearnedCoinsTheLineNamesOnlyTheHouseholdsOwn() {
    val load = loaded(DAY, failed = true)
    assertEquals("As of 21:41", CryptoWidgetStatus.asOf(load, "As of 21:41", maxRows = 3, alone = true))
    assertEquals("As of 21:41: BTC, ETH", CryptoWidgetStatus.asOf(load, "As of 21:41", maxRows = 3, alone = false))
    assertEquals("As of 21:41: BTC", CryptoWidgetStatus.asOf(load, "As of 21:41", maxRows = 1, alone = false))
    assertNull("fresh", CryptoWidgetStatus.asOf(load, null, maxRows = 3, alone = false))
    assertNull("nothing of its own", CryptoWidgetStatus.asOf(CryptoLoad.Failed, "As of 21:41", maxRows = 3, alone = false))
  }

  // --- the rows under the line ---

  private fun fit(total: Int, heightDp: Float, older: Boolean = true, fontScale: Float = 1f) =
      CryptoWidgetStatus.fit(total, heightDp, maxRows = 3, older = older, fontScale = fontScale)

  @Test fun freshPricesKeepTheRowsTheyAlwaysHad() {
    assertEquals(CryptoFit(2), fit(2, 262f, older = false))
    assertEquals(CryptoFit(1), fit(2, 139f, older = false))
    assertEquals(CryptoFit(0), fit(2, 113f, older = false))
    assertEquals(CryptoFit(2), fit(2, 170f, older = false, fontScale = 1.3f))
  }

  @Test fun underTheLineOnlyWholeRowsAreDrawn() {
    assertEquals(CryptoFit(2), fit(2, 236f))
    assertEquals("larger text makes taller rows", CryptoFit(1), fit(3, 236f, fontScale = 1.3f))
  }

  @Test fun inTheSmallestCardOnePriceStaysInsteadOfTheCount() {
    assertEquals(CryptoFit(1, more = false), fit(2, 113f))
    assertEquals(CryptoFit(1, more = false, priceOnly = true), fit(2, 67f, fontScale = 1.3f))
    assertEquals(CryptoFit(1, more = false, priceOnly = true), fit(1, 60f))
    assertEquals("no half price", CryptoFit(0), fit(2, 40f, fontScale = 1.3f))
  }
}
