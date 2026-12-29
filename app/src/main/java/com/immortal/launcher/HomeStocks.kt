/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.SystemClock
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import com.immortal.launcher.AlpacaClient.StockAnswer
import com.immortal.launcher.AlpacaClient.StockQuote
import com.immortal.launcher.ui.components.OnResumeAfterFirstComposition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The household's own part of the Stocks card, the same with and without learned tickers. */
internal data class HomeStocks(
    val tickers: List<String>,
    val configured: Boolean,
    val use24: Boolean,
    val kept: HomeStockKeep?,
) {
  /** The rows to draw; null while loading. */
  val rows: List<StockQuote>? get() = if (configured) kept?.shown(tickers) else emptyList()
}

/** Reads the tickers, keys and clock setting again on resume, so an edit applies on return. */
@Composable
internal fun rememberHomeStocks(): HomeStocks {
  val context = LocalContext.current
  var tickers by remember { mutableStateOf(StocksConfig.load(context)) }
  var configured by remember { mutableStateOf(AlpacaConfig.isConfigured(context)) }
  var use24 by remember { mutableStateOf(ImmortalSettings.use24HourClock(context)) }
  // First read happens in the remember inits above; only re-read on later resumes.
  OnResumeAfterFirstComposition {
    tickers = StocksConfig.load(context)
    configured = AlpacaConfig.isConfigured(context)
    use24 = ImmortalSettings.use24HourClock(context)
  }
  val kept = keptStockPrices(tickers, configured) {
    withContext(Dispatchers.IO) { AlpacaClient.readStockQuotes(context, tickers) }
  }
  return HomeStocks(tickers, configured, use24, kept)
}

/** The last good prices, kept through failed refreshes. Other keys start from nothing, at once. */
@Composable
internal fun keptStockPrices(
    tickers: List<String>,
    configured: Boolean,
    load: suspend () -> StockAnswer,
): HomeStockKeep? {
  // produceState keeps its value when only a key changes, so other Alpaca keys also need their own state.
  val kept = key(AlpacaConfig.revision) {
    produceHomeState<HomeStockKeep?>(initialValue = null, tickers, configured) {
      keepStockPrices(tickers, nowMs = { SystemClock.elapsedRealtime() }, wait = { homeRefreshDelay(it) }, load = load)
    }
  }
  return kept.value
}

/** The time of prices from an earlier refresh. It goes above the rows, where a card that scrolls cannot hide it. */
@Composable
internal fun StockPriceTime(stocks: HomeStocks) {
  val text = remember(stocks.kept, stocks.use24) {
    stocks.kept?.timeText(SystemClock.elapsedRealtime(), System.currentTimeMillis(), stocks.use24)
  }
  if (text != null) Text(text, color = ApprovedHomePalette.Secondary, fontSize = 18.sp, lineHeight = 24.sp, maxLines = 1)
}
