/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlin.math.abs
import com.immortal.launcher.ui.components.OnResumeAfterFirstComposition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Crypto price widget: a compact list of the user's tracked coins (symbol · price · 24h change),
 * refreshed from CoinGecko every 30 min, and after failures in the steps of Stocks. Tapping opens the
 * coin editor. Change is green/red like the stock convention. Re-reads the coin list on resume so
 * an edit applies on return home. After a failed refresh the saved prices stay, with their time.
 */
@Composable
internal fun ImmortalCryptoWidget(modifier: Modifier = Modifier, maxRows: Int = 5) {
  val crypto = rememberHomeCrypto()
  // Jarvis personalization (off by default): learned coins follow the household's own; nothing changes without them.
  // Who is there decides this and can change often, so the prices above are shared and survive the switch.
  val interests = rememberInterestWidgets()
  if (interests != null && interests.picks.coins.isNotEmpty()) {
    LearnedCryptoWidget(interests, crypto, modifier, maxRows)
    return
  }
  val context = androidx.compose.ui.platform.LocalContext.current
  val open: () -> Unit = { context.openApprovedHomeSettings("crypto") }
  val asOf = CryptoWidgetStatus.asOf(crypto.load, crypto.time, maxRows, alone = true)
  ImmortalWidgetShell(title = "Crypto", openPage = "crypto", modifier = modifier.tvFocusableRow { open() },
      scrollContent = false, asOf = asOf) {
    val rows = crypto.load.quotes
    val message = CryptoWidgetStatus.message(crypto.coins.size, crypto.load)
    when {
      message != null -> ApprovedHomeWidgetMessage(message)
      // Fit whole rows to the card (it shrinks when a shared note shows on Home) and say how
      // many coins are hidden, instead of clipping the last row mid-line.
      else -> BoxWithConstraints(Modifier.fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale
        val fit = remember(rows.size, maxHeight, maxRows, asOf != null, fontScale) {
          CryptoWidgetStatus.fit(rows.size, maxHeight.value, maxRows, older = asOf != null, fontScale = fontScale)
        }
        val visible = fit.rows
        Column(verticalArrangement = Arrangement.spacedBy(CRYPTO_GAP_DP.dp)) {
          rows.take(visible).forEach { q -> CryptoRow(q, fit.priceOnly) }
          val hidden = if (fit.more) minOf(rows.size, maxRows) - visible else 0
          if (hidden > 0) Text(if (visible == 0) "$hidden ${if (hidden == 1) "coin" else "coins"}"
              else "$hidden more ${if (hidden == 1) "coin" else "coins"}",
              color = ApprovedHomePalette.Secondary, fontSize = 18.sp, lineHeight = 24.sp, maxLines = 1)
        }
      }
    }
  }
}

/**
 * The household's own part of the Crypto card, the same with and without learned coins. [time] is when the prices are
 * from, null while they are from the latest refresh.
 */
internal data class HomeCrypto(val coins: List<CryptoConfig.Coin>, val load: CryptoLoad, val time: String?)

@Composable
internal fun rememberHomeCrypto(): HomeCrypto {
  val context = LocalContext.current
  var coins by remember { mutableStateOf(CryptoConfig.load(context)) }
  // First read happens in the remember init above; only re-read on later resumes (an edit on return).
  OnResumeAfterFirstComposition { coins = CryptoConfig.load(context) }
  val load = keptCryptoPrices(coins, online = { HomeConnectivity.isConnected(context) }) {
    withContext(Dispatchers.IO) { CryptoFeed.load(context, coins) }
  }
  return HomeCrypto(coins, load, rememberCryptoTime(load))
}

/**
 * The latest prices of [coins]. Failures in a row are counted over a pause, so showing the page starts no new burst. A
 * network that comes back ([online], looked at only after a failure) ends the wait at once, as in Stocks.
 */
@Composable
internal fun keptCryptoPrices(
    coins: List<CryptoConfig.Coin>,
    online: suspend () -> Boolean,
    load: suspend () -> CryptoLoad,
): CryptoLoad {
  var returns by remember { mutableIntStateOf(0) }
  val misses = remember(coins, returns) { mutableIntStateOf(0) }
  val prices by produceHomeState<CryptoLoad>(initialValue = CryptoLoad.Loading, coins, returns) {
    while (true) {
      val read = load()
      value = read
      misses.intValue = CryptoWidgetStatus.misses(misses.intValue, read)
      homeRefreshDelay(CryptoWidgetStatus.nextRefreshMs(misses.intValue))
    }
  }
  OnNetworkReturn(failed = CryptoWidgetStatus.failed(prices), returns, online) { returns++ }
  return prices
}

/**
 * When the prices of [load] are from, null while they are from the latest refresh ([CryptoWidgetStatus.timeText]). Told
 * again on resume, when they become overdue and when a new day begins, also while the page is hidden: a slide back shows
 * the card before it counts as active, and the time must already be there.
 */
@Composable
internal fun rememberCryptoTime(load: CryptoLoad): String? {
  val context = LocalContext.current
  var use24 by remember { mutableStateOf(ImmortalSettings.use24HourClock(context)) }
  var drawings by remember { mutableIntStateOf(0) }
  OnResumeAfterFirstComposition {
    use24 = ImmortalSettings.use24HourClock(context)
    drawings++
  }
  LaunchedEffect(load, drawings) {
    delay(CryptoWidgetStatus.redrawInMs(load, System.currentTimeMillis()) ?: return@LaunchedEffect)
    drawings++
  }
  return CryptoWidgetStatus.timeText(load, System.currentTimeMillis(), use24)
}

// Crypto row budget: 35sp price line + 8dp + 32dp pill row; 16dp between rows; 24sp footer.
internal const val CRYPTO_ROW_DP = 76f
internal const val CRYPTO_GAP_DP = 16f
internal const val CRYPTO_FOOTER_DP = 24f

/** One coin line: symbol · 7d sparkline · price · tinted change pill (Dusk Aurora); [priceOnly] is its first line. */
@Composable
internal fun CryptoRow(q: CryptoFeed.Quote, priceOnly: Boolean = false) {
  Column(Modifier.fillMaxWidth()) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
      Text(q.symbol, color = ApprovedHomePalette.Text, fontSize = 26.sp, lineHeight = 35.sp,
          fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f))
      Text(formatUsd(q.usd), color = ApprovedHomePalette.Text, fontSize = 26.sp, lineHeight = 35.sp,
          maxLines = 1)
    }
    if (!priceOnly && (q.spark.size >= 2 || q.change24h != null)) {
      Row(Modifier.fillMaxWidth().padding(top = 8.dp),
          horizontalArrangement = Arrangement.spacedBy(12.dp),
          verticalAlignment = Alignment.CenterVertically) {
        if (q.spark.size >= 2) Sparkline(q.spark, up = (q.change24h ?: 0.0) >= 0,
            modifier = Modifier.size(width = 64.dp, height = 22.dp))
        q.change24h?.let { ChangePill(it) }
      }
    }
  }
}

/**
 * A tinted percent-change pill: soft green/red fill with a saturated label (the mock's `.chg`).
 * Fixed min-width keeps columns of pills aligned.
 */
@Composable
internal fun ChangePill(pct: Double, modifier: Modifier = Modifier) {
  val up = pct >= 0
  val palette = com.immortal.launcher.ui.theme.LocalApprovedPalette.current
  val tint = if (up) palette.green else if (palette.dark) Color(0xFFFFC8B9) else palette.error
  Text(
      "%s%.1f%%".format(if (up) "+" else "−", kotlin.math.abs(pct)),
      color = tint,
      fontSize = 18.sp,
      lineHeight = 24.sp,
      fontWeight = FontWeight.Medium,
      textAlign = androidx.compose.ui.text.style.TextAlign.End,
      modifier =
          modifier
              .clip(RoundedCornerShape(7.dp))
              .background(tint.copy(alpha = .14f))
              .padding(horizontal = 8.dp, vertical = 4.dp)
              .widthIn(min = 56.dp),
  )
}

/** A tiny price polyline, tinted by direction — the widget-row mini chart from the mock. */
@Composable
private fun Sparkline(points: List<Double>, up: Boolean, modifier: Modifier = Modifier) {
  val palette = com.immortal.launcher.ui.theme.LocalApprovedPalette.current
  val color = if (up) palette.green else if (palette.dark) Color(0xFFFFC8B9) else palette.error
  Canvas(modifier) {
    val min = points.min()
    val max = points.max()
    val range = (max - min).takeIf { it > 0 } ?: 1.0
    val stepX = size.width / (points.size - 1)
    val path = androidx.compose.ui.graphics.Path()
    points.forEachIndexed { i, p ->
      val x = i * stepX
      val y = (size.height * (1f - ((p - min) / range).toFloat())).coerceIn(0f, size.height)
      if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    drawPath(
        path,
        color,
        style = androidx.compose.ui.graphics.drawscope.Stroke(
            width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
  }
}

/** "–" without a price. Compact USD formatting: whole dollars for big prices, cents for sub-$100 (e.g. altcoins). */
internal fun formatUsd(v: Double): String =
    when {
      !v.isFinite() -> "–"
      v >= 1000 -> "$%,.0f".format(v)
      v >= 1 -> "$%,.2f".format(v)
      else -> "$%.4f".format(v)
    }

/**
 * News headlines widget: aggregates the latest titles across the user's configured RSS/Atom feeds
 * ([NewsConfig]) every 30 min; a failed feed sooner ([NewsPace]), and its old headlines say so. Tapping a
 * headline opens its article link in the browser; tapping the chrome (or when empty) opens the feed editor. Re-reads feeds on resume.
 */
@Composable
internal fun ImmortalNewsWidget(modifier: Modifier = Modifier, maxRows: Int = 5) {
  // Jarvis personalization (off by default): learned topics become topic feeds after the household's own.
  val interests = rememberInterestWidgets()
  if (interests != null && interests.picks.topics.isNotEmpty()) {
    LearnedNewsWidget(interests, modifier, maxRows)
    return
  }
  val context = androidx.compose.ui.platform.LocalContext.current
  var feeds by remember { mutableStateOf(NewsConfig.load(context)) }
  // First read happens in the remember init above; only re-read on later resumes (an edit on return).
  OnResumeAfterFirstComposition { feeds = NewsConfig.load(context) }
  val loader = remember(context) { NewsLoader.of(context) }
  val read = keptHomeNews(feeds, loader, online = { HomeConnectivity.isConnected(context) })
  val news = read.news
  val asOf = rememberNewsAsOf(feeds, read, alone = true)
  val sourceTime = rememberNewsSourceTime()
  val named = sourceTime != null
  // Interleave feeds so no single source dominates the (short) list.
  val headlines = remember(feeds, news, named) { newsLists(feeds, news, named)?.let(::interleave) }
  val openEditor: () -> Unit = { context.openApprovedHomeSettings("news") }
  val openArticle: (String?) -> Unit = { link ->
    if (link.isNullOrBlank()) openEditor()
    else runCatching {
      context.startActivity(
          Intent(Intent.ACTION_VIEW, android.net.Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
  }
  ImmortalWidgetShell(title = "News", openPage = "news", modifier = modifier.tvFocusableRow { openEditor() },
      scrollContent = feeds.isEmpty() || headlines.isNullOrEmpty(), asOf = asOf?.full, asOfShort = asOf?.short) {
    val rows = headlines
    when {
      feeds.isEmpty() -> ApprovedHomeWidgetMessage("Add a feed to see headlines")
      rows == null -> ApprovedHomeWidgetMessage("Loading…")
      rows.isEmpty() -> ApprovedHomeWidgetMessage(noNewsMessage(read))
      else ->
          WholeRowColumn(gap = 16.dp) { room ->
            rows.take(maxRows).forEach { h -> NewsHeadlineRow(h, sourceTime, room) { openArticle(h.link) } }
          }
    }
  }
}

/** Round-robin merge of per-feed headline lists so each source is represented near the top. */
private fun interleave(lists: List<List<NewsFeed.Headline>>): List<NewsFeed.Headline> {
  val out = ArrayList<NewsFeed.Headline>()
  val max = lists.maxOfOrNull { it.size } ?: 0
  for (i in 0 until max) {
    for (l in lists) l.getOrNull(i)?.let { out.add(it) }
  }
  return out
}

/**
 * Stocks quote widget ([StocksConfig] + [AlpacaConfig]). Lists tracked tickers with last price and
 * daily change (green/red) on the 30-min/1-min cadence. Requires Alpaca credentials — shows a
 * "connect" prompt until configured. Tapping opens the editor. Data is IEX real-time (free tier).
 * A failed refresh keeps the last prices, with their time ([HomeStockKeep]).
 */
@Composable
internal fun ImmortalStocksWidget(modifier: Modifier = Modifier, maxRows: Int = 5) {
  val stocks = rememberHomeStocks()
  // Jarvis personalization (off by default): learned tickers follow the household's own; nothing changes without them.
  // Who is there decides this and can change often, so the prices above are shared and survive the switch.
  val interests = rememberInterestWidgets()
  if (interests != null && interests.picks.tickers.isNotEmpty()) {
    LearnedStocksWidget(interests, stocks, modifier, maxRows)
    return
  }
  val context = androidx.compose.ui.platform.LocalContext.current
  val open: () -> Unit = { context.openApprovedHomeSettings("stocks") }
  ImmortalWidgetShell(title = "Stocks", openPage = "stocks", modifier = modifier.tvFocusableRow { open() },
      asOf = stocks.asOf(maxRows)) {
    val rows = stocks.rows
    when {
      !stocks.configured -> ApprovedHomeWidgetMessage("Tap to connect Alpaca")
      stocks.tickers.isEmpty() -> ApprovedHomeWidgetMessage("Add tickers to track")
      rows == null -> ApprovedHomeWidgetMessage("Loading…")
      rows.isEmpty() -> ApprovedHomeWidgetMessage("No quotes")
      else ->
          Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            rows.take(maxRows).forEach { q -> StockRow(q) }
          }
    }
  }
}

/** One ticker line: symbol · last price · tinted daily-change pill (Dusk Aurora). */
@Composable
internal fun StockRow(q: AlpacaClient.StockQuote) {
  Column(Modifier.fillMaxWidth()) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
      Text(q.symbol, color = ApprovedHomePalette.Text, fontSize = 26.sp, lineHeight = 35.sp,
          fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f))
      Text("$%,.2f".format(q.last), color = ApprovedHomePalette.Text, fontSize = 26.sp,
          lineHeight = 35.sp, maxLines = 1)
    }
    ChangePill(q.changePct, Modifier.padding(top = 8.dp))
  }
}

/**
 * Options scanner widget ([OptionsScanConfig] + [AlpacaConfig]). Lists option contracts across the
 * configured underlyings whose Alpaca-computed delta falls in the user's band (default 0.20–0.30) —
 * a premium-selling shortlist. Refreshes every 60 min (option chains are heavier and free data is
 * 15-min delayed anyway), and after failures in the steps of Stocks. A failed refresh keeps the last
 * result, with its time ([OptionsKeep]). Requires Alpaca credentials; tap opens the editor.
 */
@Composable
internal fun ImmortalOptionsWidget(modifier: Modifier = Modifier, maxRows: Int = 5) {
  val context = androidx.compose.ui.platform.LocalContext.current
  var asked by remember { mutableStateOf(OptionsAsked.load(context)) }
  var use24 by remember { mutableStateOf(ImmortalSettings.use24HourClock(context)) }
  var drawnAtMs by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
  // First read happens in the remember inits above; only re-read on later resumes.
  OnResumeAfterFirstComposition {
    asked = OptionsAsked.load(context)
    use24 = ImmortalSettings.use24HourClock(context)
    drawnAtMs = SystemClock.elapsedRealtime()
  }
  val kept = keptOptions(asked, online = { HomeConnectivity.isConnected(context) }) { now ->
    withContext(Dispatchers.IO) {
      val worker = kotlinx.coroutines.currentCoroutineContext()
      OptionsScanner.scan(context, now.tickers, now.type, now.deltaMin, now.deltaMax, now.expiryDays,
          checkCancelled = { worker.ensureActive() })
    }
  }
  val nowMs = maxOf(drawnAtMs, SystemClock.elapsedRealtime())
  val shown = kept?.current(nowMs)
  LaunchedEffect(kept, drawnAtMs) {
    val wait = kept?.redrawInMs(SystemClock.elapsedRealtime(), System.currentTimeMillis()) ?: return@LaunchedEffect
    delay(wait)
    drawnAtMs = SystemClock.elapsedRealtime()
  }
  val ready = asked.configured && asked.tickers.isNotEmpty()
  val wallMs = System.currentTimeMillis()
  val open: () -> Unit = { context.openApprovedHomeSettings("options") }
  ImmortalWidgetShell(title = "Options", openPage = "options",
      modifier = modifier.tvFocusableRow { open() },
      asOf = if (ready) shown?.timeText(nowMs, wallMs, use24, maxRows) else null,
      asOfShort = shown?.timeText(nowMs, wallMs, use24, maxRows, names = false)) {
    Text("${"%.2f–%.2f".format(asked.deltaMin, asked.deltaMax)} delta band",
        color = ApprovedHomePalette.Secondary, fontSize = 18.sp, lineHeight = 24.sp,
        modifier = Modifier.padding(bottom = 12.dp))
    when {
      !asked.configured -> ApprovedHomeWidgetMessage("Tap to connect Alpaca")
      asked.tickers.isEmpty() -> ApprovedHomeWidgetMessage("Add tickers to scan")
      shown == null -> ApprovedHomeWidgetMessage("Scanning…")
      shown.hits.isEmpty() -> ApprovedHomeWidgetMessage(shown.words)
      else ->
          Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            shown.hits.take(maxRows).forEach { h -> OptionRow(h) }
          }
    }
  }
}

/** Everything a scan depends on, except the keys themselves. */
internal data class OptionsAsked(
    val tickers: List<String>,
    val configured: Boolean,
    val type: String,
    val deltaMin: Double,
    val deltaMax: Double,
    val expiryDays: Int,
) {
  companion object {
    fun load(context: android.content.Context) = OptionsAsked(OptionsScanConfig.tickers(context), AlpacaConfig.isConfigured(context),
        OptionsScanConfig.type(context), OptionsScanConfig.deltaMin(context), OptionsScanConfig.deltaMax(context),
        OptionsScanConfig.expiryDays(context))
  }
}

/**
 * The last good result of [scan], kept through failed ones. Other keys or anything else [asked] start from nothing, at
 * once. A network that comes back ([online], looked at only while something is lacking) ends the wait.
 */
@Composable
internal fun keptOptions(
    asked: OptionsAsked,
    online: suspend () -> Boolean,
    scan: suspend (OptionsAsked) -> OptionsScanner.Answer,
): OptionsKeep? =
    // produceState keeps its value when only a key changes, so each question needs its own state.
    key(AlpacaConfig.revision, asked) {
      var returns by remember { mutableIntStateOf(0) }
      val misses = remember(returns) { mutableIntStateOf(0) }
      val kept by produceHomeState<OptionsKeep?>(initialValue = null, returns) {
        while (true) {
          value = value?.current(SystemClock.elapsedRealtime())
          val answer = scan(asked)
          val now = SystemClock.elapsedRealtime()
          val next = OptionsKeep.after(value, answer, now) { OptionsScanner.nearest(it, asked.deltaMin, asked.deltaMax) }
          value = next
          misses.intValue = OptionsKeep.misses(misses.intValue, answer)
          homeRefreshDelay(next.waitMs(misses.intValue, now))
        }
      }
      OnNetworkReturn(failed = kept?.lacking == true, returns, online) { returns++ }
      kept
    }

/** One scanner row: "AAPL 300C 12/20" · delta · mid price. */
@Composable
private fun OptionRow(h: OptionsScanner.Hit) {
  val label = "${h.underlying} ${strikeLabel(h.strike)}${if (h.call) "C" else "P"} ${expiryShort(h.expiry)}"
  Column(Modifier.fillMaxWidth()) {
    Text(label, color = ApprovedHomePalette.Text, fontSize = 26.sp, lineHeight = 35.sp,
        fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
      Text("Δ%.2f".format(kotlin.math.abs(h.delta)), color = ApprovedHomePalette.Accent,
          fontSize = 18.sp, lineHeight = 24.sp)
      h.mid?.let { Text("$%.2f".format(it), color = ApprovedHomePalette.Secondary,
          fontSize = 22.sp, lineHeight = 30.sp) }
    }
  }
}

/** Whole-dollar strike when integral (300), else two decimals (302.50). */
private fun strikeLabel(strike: Double): String =
    if (strike == strike.toLong().toDouble()) "${strike.toLong()}" else "%.2f".format(strike)

/** "2024-12-20" -> "12/20". */
private fun expiryShort(iso: String): String =
    iso.split("-").let { if (it.size == 3) "${it[1]}/${it[2]}" else iso }
