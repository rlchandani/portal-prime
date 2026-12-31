/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TickerSymbolTest {
  @Test fun realSymbolsAreCleanedAndTheRestRefused() {
    assertEquals("BRK.B", TickerSymbol.clean(" brk.b "))
    assertEquals("BF-B", TickerSymbol.clean("BF-B"))
    listOf("", "  ", "T&X", "A B", "AAPL,MSFT", ".A", "ABCDEFGHIJKL").forEach { assertNull(it, TickerSymbol.clean(it)) }
  }

  @Test fun aRefusedSymbolIsNotStored() {
    val context = PrefsPortal().context
    assertFalse(StocksConfig.add(context, "T&X"))
    assertTrue(StocksConfig.add(context, "aapl"))
    assertTrue("already there", StocksConfig.add(context, "AAPL"))
    assertEquals(listOf("AAPL"), StocksConfig.load(context))
    assertFalse(OptionsScanConfig.addTicker(context, "T&X"))
    assertTrue(OptionsScanConfig.tickers(context).isEmpty())
  }

  @Test fun aSymbolSavedTwiceIsListedOnceAndRemovedWhole() {
    val portal = PrefsPortal()
    listOf("immortal_stocks", "immortal_options").forEach {
      portal.prefs(it).edit().putString("tickers", """["AAPL","MSFT","aapl "]""").apply()
    }
    val context = portal.context
    assertEquals(listOf("AAPL", "MSFT"), StocksConfig.load(context))
    assertEquals(listOf("AAPL", "MSFT"), OptionsScanConfig.tickers(context))
    StocksConfig.remove(context, "AAPL")
    OptionsScanConfig.removeTicker(context, "AAPL")
    assertEquals(listOf("MSFT"), StocksConfig.load(context))
    assertEquals(listOf("MSFT"), OptionsScanConfig.tickers(context))
  }

  @Test fun aBadSymbolSavedLongAgoIsLeftOutAndTheRestCanStillBeRemoved() {
    val saved = """["aapl","T&X","","BRK.B","A B"]"""
    val portal = PrefsPortal()
    listOf("immortal_stocks", "immortal_options").forEach { portal.prefs(it).edit().putString("tickers", saved).apply() }
    val context = portal.context
    assertEquals(listOf("AAPL", "BRK.B"), StocksConfig.load(context))
    assertEquals(listOf("AAPL", "BRK.B"), OptionsScanConfig.tickers(context))
    StocksConfig.remove(context, "aapl")
    OptionsScanConfig.removeTicker(context, "BRK.B")
    assertEquals(listOf("BRK.B"), StocksConfig.load(context))
    assertEquals(listOf("AAPL"), OptionsScanConfig.tickers(context))
    assertTrue(TickerSymbol.decodeList("not json").isEmpty())
  }
}
