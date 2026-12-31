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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.immortal.launcher.memory.InterestWidgets
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.delay

/**
 * When the News card reads its feeds again: all of them every half hour, and in between only those that failed, after 1, 2,
 * 5 and then every 15 minutes. So one bad feed never makes the others load again. Times are elapsed time (since boot).
 */
internal class NewsPace {
  private var misses = 0
  private var allReadAtMs: Long? = null

  fun allDue(nowMs: Long): Boolean = allReadAtMs?.let { nowMs - it >= REFRESH_MS } ?: true

  /** How long to wait after a read of [all] feeds, or of the failed ones, that left some [missed] or not. */
  fun waitMs(all: Boolean, missed: Boolean, nowMs: Long): Long {
    val readAt = allReadAtMs.takeIf { !all } ?: nowMs
    allReadAtMs = readAt
    misses = if (missed) misses + 1 else 0
    val untilAll = (readAt + REFRESH_MS - nowMs).coerceAtLeast(MIN_WAIT_MS)
    return if (missed) minOf(newsRetryMs(misses), untilAll) else untilAll
  }

  /** The network is back: the steps start again. */
  fun restart() { misses = 0 }

  companion object {
    const val REFRESH_MS = 30L * 60 * 1000
    private const val MIN_WAIT_MS = 1_000L
  }
}

private val NEWS_RETRY_MINUTES = listOf(1L, 2L, 5L, 15L)

/** Time to the next try after [misses] (1 or more) in a row. */
internal fun newsRetryMs(misses: Int): Long =
    NEWS_RETRY_MINUTES[misses.coerceIn(1, NEWS_RETRY_MINUTES.size) - 1] * 60_000L

/**
 * The headlines of [feeds], read while Home is shown. A network that comes back ([online], looked at only after a
 * failure) ends the wait at once, as in Stocks.
 */
@Composable
internal fun keptHomeNews(feeds: List<NewsConfig.Feed>, loader: NewsLoader, online: suspend () -> Boolean): HomeNews {
  var returns by remember { mutableIntStateOf(0) }
  val pace = remember(feeds) { NewsPace() }
  val read by produceHomeState(initialValue = HomeNews(), feeds, returns) {
    while (true) {
      val all = pace.allDue(SystemClock.elapsedRealtime())
      val now = loader.load(feeds, value, all) { value = it }
      homeRefreshDelay(pace.waitMs(all, now.missed.isNotEmpty(), SystemClock.elapsedRealtime()))
    }
  }
  OnNetworkReturn(failed = read.missed.isNotEmpty(), returns, online) {
    pace.restart()
    returns++
  }
  return read
}

/** A learned topic and its headlines. */
internal typealias TopicNews = Pair<InterestWidgets.Item, List<InterestWidgets.Dated>>

/** The learned [topics]' headlines: every 15 minutes, and when not one topic gave any, in the steps of [keptHomeNews]. */
@Composable
internal fun keptTopicNews(
    topics: List<InterestWidgets.Item>,
    online: suspend () -> Boolean,
    load: suspend () -> List<TopicNews>,
): List<TopicNews>? {
  var returns by remember { mutableIntStateOf(0) }
  val misses = remember(topics, returns) { mutableIntStateOf(0) }
  val read by produceHomeState<List<TopicNews>?>(initialValue = null, topics, returns) {
    while (true) {
      val now = load()
      value = now
      misses.intValue = if (topics.isNotEmpty() && gaveNothing(now)) misses.intValue + 1 else 0
      homeRefreshDelay(if (misses.intValue == 0) TOPICS_REFRESH_MS else newsRetryMs(misses.intValue))
    }
  }
  OnNetworkReturn(failed = topics.isNotEmpty() && read?.let(::gaveNothing) == true, returns, online) { returns++ }
  return read
}

private const val TOPICS_REFRESH_MS = 15L * 60 * 1000

private fun gaveNothing(read: List<TopicNews>): Boolean = read.all { it.second.isEmpty() }

/**
 * What the card says without a headline once everything was asked. [onlyTopics]: it has learned topics and no feed. Their
 * search always finds something, so without a headline it wasn't reached.
 */
internal fun noNewsMessage(read: HomeNews, onlyTopics: Boolean = false): String =
    if (read.missed.isEmpty() && !onlyTopics) "No headlines" else "Can't reach the news"

/** [full] where it fits, else [short]. */
internal data class NewsAsOf(val full: String, val short: String)

/**
 * "From 7:10 AM" while the headlines are an old copy; null while they are new. When only some feeds failed, or with other
 * headlines in the card (not [alone]), it names them: "BBC from 7:10 AM". Of several times the oldest counts. [time] words one.
 */
internal fun newsAsOf(feeds: List<NewsConfig.Feed>, read: HomeNews, alone: Boolean, time: (Long) -> String): NewsAsOf? {
  val shown = feeds.distinctBy { it.url }.filter { !read.news[it.url].isNullOrEmpty() }
  val old = shown.filter { it.url in read.missed }
  if (old.isEmpty()) return null
  val from = "from " + (old.mapNotNull { read.readAtMs[it.url] }.filter { it > 0L }.minOrNull()?.let(time) ?: "earlier")
  if (alone && old.size == shown.size) return from.replaceFirstChar { it.uppercase() }.let { NewsAsOf(it, it) }
  val short = "${old.size} ${if (old.size == 1) "feed" else "feeds"} $from"
  val names = old.mapNotNull(NewsSource::name)
  return NewsAsOf(if (names.size == old.size) "${names.joinToString(", ")} $from" else short, short)
}

/** [newsAsOf] for the card, drawn again when a new day changes how the time is worded. */
@Composable
internal fun rememberNewsAsOf(feeds: List<NewsConfig.Feed>, read: HomeNews, alone: Boolean): NewsAsOf? {
  val use24 = rememberUse24OnHome()
  var draws by remember { mutableIntStateOf(0) }
  val old = read.missed.isNotEmpty()
  LaunchedEffect(old, draws) {
    if (!old) return@LaunchedEffect
    delay(olderPricesRedrawMs(System.currentTimeMillis(), TimeZone.getDefault()))
    draws++
  }
  return remember(feeds, read, alone, use24, draws) {
    val nowMs = System.currentTimeMillis()
    newsAsOf(feeds, read, alone) { readTime(it, nowMs, use24, TimeZone.getDefault(), Locale.getDefault()) }
  }
}
