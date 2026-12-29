/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rates saved before a currency was added to the list must not hide it, nor cause repeated requests. */
class ConverterAddedCurrencyTest {
  private val portal = PrefsPortal()
  private val requests = mutableListOf<String>()

  @Test fun theRupeeIsOfferedAndTheFirstPairStays() {
    assertTrue("INR" in Converter.CURRENCIES)
    assertEquals(listOf("EUR", "USD"), Converter.CURRENCIES.take(2))
  }

  @Test fun freshRatesFromBeforeTheUpdateAreFetchedAgainOnce() {
    save(OLD)
    assertNull(Converter.freshExchangeRateSnapshot(portal.context, "USD", "INR"))
    assertEquals(CurrencyRate(88.5, "2026-12-28", saved = false), rate("INR", WITH_RUPEE))
    assertTrue(requests.single(), "from=USD" in requests.single() && "INR" in requests.single())
    assertEquals(CurrencyRate(88.5, "2026-12-28", saved = true), rate("INR", WITH_RUPEE))
    assertEquals(1, requests.size)
  }

  @Test fun currenciesInTheOldRatesNeedNoRequest() {
    save(OLD)
    assertEquals(CurrencyRate(0.9, "2026-12-24", saved = true), rate("EUR", WITH_RUPEE))
    assertEquals(0, requests.size)
  }

  @Test fun anAnswerWithoutTheCurrencyIsNotAskedForAgainWhileFresh() {
    save(OLD)
    repeat(3) { assertNull(rate("INR", OLD)) }
    assertEquals(1, requests.size)
    save(OLD, ageHours = 7)
    assertNull(rate("INR", OLD))
    assertEquals(2, requests.size)
  }

  @Test fun offlineKeepsTheOldRatesAndTriesAgainLater() {
    save(OLD)
    assertNull(rate("INR", null))
    assertEquals(CurrencyRate(0.9, "2026-12-24", saved = true), rate("EUR", null))
    assertEquals(88.5, rate("INR", WITH_RUPEE)!!.value, 0.0)
    assertEquals(2, requests.size)
  }

  private fun rate(to: String, answer: String?): CurrencyRate? =
      Converter.exchangeRateSnapshot(portal.context, "USD", to) { url ->
        requests += url
        answer
      }

  private fun save(json: String, ageHours: Long = 0) {
    portal.prefs("immortal_converter").edit().putString("rates_USD", json)
        .putLong("rates_USD_ts", System.currentTimeMillis() - ageHours * 60 * 60 * 1000).apply()
  }

  private companion object {
    const val OLD = """{"amount":1.0,"base":"USD","date":"2026-12-24","rates":{"EUR":0.9,"GBP":0.8}}"""
    const val WITH_RUPEE =
        """{"amount":1.0,"base":"USD","date":"2026-12-28","rates":{"EUR":0.9,"GBP":0.8,"INR":88.5}}"""
  }
}
