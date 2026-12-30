/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.immortal.launcher.AlpacaClient.StockAnswer
import com.immortal.launcher.AlpacaClient.StockQuote
import com.immortal.launcher.ui.components.OnResumeAfterFirstComposition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The household's own part of the Stocks card, the same with and without learned tickers. [time] is when the prices are
 * from, null while they are from the latest refresh.
 */
internal data class HomeStocks(
    val tickers: List<String>,
    val configured: Boolean,
    val kept: HomeStockKeep?,
    val time: String? = null,
) {
  /** The rows to draw; null while loading. */
  val rows: List<StockQuote>? get() = if (configured) kept?.shown(tickers) else emptyList()

  /**
   * The line with the time of the first [maxRows] rows, null when they need none. With other prices in the card (not
   * [alone]) it names its rows: "As of 9:41 AM: AAPL, MSFT".
   */
  fun asOf(maxRows: Int, alone: Boolean = true): String? {
    val names = rows.orEmpty().take(maxRows).map { it.symbol }
    if (time == null || names.isEmpty()) return null
    return if (alone) time else "$time: ${names.joinToString(", ")}"
  }
}

/** Reads the tickers, keys and clock setting again on resume, so an edit applies on return. */
@Composable
internal fun rememberHomeStocks(): HomeStocks {
  val context = LocalContext.current
  var tickers by remember { mutableStateOf(StocksConfig.load(context)) }
  var configured by remember { mutableStateOf(AlpacaConfig.isConfigured(context)) }
  var use24 by remember { mutableStateOf(ImmortalSettings.use24HourClock(context)) }
  var drawnAtMs by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
  // First read happens in the remember inits above; only re-read on later resumes.
  OnResumeAfterFirstComposition {
    tickers = StocksConfig.load(context)
    configured = AlpacaConfig.isConfigured(context)
    use24 = ImmortalSettings.use24HourClock(context)
    drawnAtMs = SystemClock.elapsedRealtime()
  }
  val kept = keptStockPrices(tickers, configured, online = { HomeConnectivity.isConnected(context) }) {
    withContext(Dispatchers.IO) { AlpacaClient.readStockQuotes(context, tickers) }
  }
  val nowMs = maxOf(drawnAtMs, SystemClock.elapsedRealtime())
  val shown = kept?.current(nowMs)
  val time = shown?.timeText(nowMs, System.currentTimeMillis(), use24)
  // Also while the page is hidden: a slide back shows it before it counts as active, and the time must already be there.
  LaunchedEffect(kept, drawnAtMs) {
    val wait = kept?.redrawInMs(SystemClock.elapsedRealtime(), System.currentTimeMillis()) ?: return@LaunchedEffect
    delay(wait)
    drawnAtMs = SystemClock.elapsedRealtime()
  }
  return HomeStocks(tickers, configured, shown, time)
}

/**
 * The last good prices, kept through failed refreshes. Other keys start from nothing, at once. Other tickers, and a
 * network that comes back ([online], looked at only after a failure), end the wait at once and start its steps again.
 */
@Composable
internal fun keptStockPrices(
    tickers: List<String>,
    configured: Boolean,
    online: suspend () -> Boolean,
    load: suspend () -> StockAnswer,
): HomeStockKeep? =
    // produceState keeps its value when only a key changes, so other Alpaca keys also need their own state.
    key(AlpacaConfig.revision) {
      var returns by remember { mutableIntStateOf(0) }
      val misses = remember(tickers, configured, returns) { mutableIntStateOf(0) }
      val kept by produceHomeState<HomeStockKeep?>(initialValue = null, tickers, configured, returns) {
        keepStockPrices(tickers, misses, nowMs = { SystemClock.elapsedRealtime() }, wait = { homeRefreshDelay(it) },
            load = load)
      }
      OnNetworkReturn(failed = kept?.failed == true, returns, online) { returns++ }
      kept
    }

/**
 * Calls [onReturn] when the network comes back after a refresh [failed], also when it went over a pause. [returns] is
 * how often it did, so the next return counts too.
 */
@Composable
internal fun OnNetworkReturn(failed: Boolean, returns: Int, online: suspend () -> Boolean, onReturn: () -> Unit) {
  val offline = remember { mutableStateOf(false) }
  val watch = failed && LocalApprovedLauncherPageActive.current
  LaunchedEffect(watch, returns) {
    if (watch) {
      awaitNetworkReturn(offline, online, wait = { delay(it) })
      onReturn()
    }
  }
}
