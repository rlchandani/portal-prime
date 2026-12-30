/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Headlines by feed address. A feed that is missing has not been read yet; an empty one gave nothing. */
internal typealias NewsByFeed = Map<String, List<NewsFeed.Headline>>

/**
 * Reads the News widget's feeds: what is saved first, then all of them side by side, shown together at the
 * end so headlines move once and not per feed. [saved] and [refresh] run on [io] and return null when they
 * have nothing. [onFailure] gets a read that threw; it must not log the feed's address.
 */
internal class NewsLoader(
    private val saved: suspend (String) -> List<NewsFeed.Headline>?,
    private val refresh: suspend (String) -> List<NewsFeed.Headline>?,
    private val onFailure: (Exception) -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {

  /**
   * Calls [show] twice, in the caller's context: with [shown] plus the saved headlines of feeds not in it (no
   * network), and with the refreshed ones, which are also returned. A feed that fails keeps what it had.
   */
  suspend fun load(feeds: List<NewsConfig.Feed>, shown: NewsByFeed, show: (NewsByFeed) -> Unit): NewsByFeed {
    val urls = feeds.map { it.url }.distinct()
    val before = withContext(io) {
      urls.mapNotNull { url -> (shown[url] ?: read(url, saved))?.let { url to it } }.toMap()
    }
    show(before)
    val slots = Semaphore(MAX_AT_ONCE)
    val reads = coroutineScope {
      urls.map { url -> async(io) { slots.withPermit { read(url, refresh) } } }.awaitAll()
    }
    val after = urls.zip(reads).associate { (url, fresh) -> url to (fresh ?: before[url].orEmpty()) }
    show(after)
    return after
  }

  private suspend fun read(url: String, from: suspend (String) -> List<NewsFeed.Headline>?): List<NewsFeed.Headline>? =
      try {
        from(url)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        onFailure(e)
        null
      }

  companion object {
    /** Enough that one slow site holds up nobody, few enough for a Portal's memory and Wi-Fi. */
    const val MAX_AT_ONCE = 3
    private const val TAG = "NewsLoader"

    fun of(context: Context): NewsLoader {
      val app = context.applicationContext
      return NewsLoader(
          saved = { url -> NewsFeed.saved(app, url) },
          refresh = { url -> NewsFeed.read(app, url) },
          onFailure = { e -> Log.w(TAG, "a feed could not be read: ${e.javaClass.simpleName}") })
    }
  }
}

/**
 * How long until the feeds are read again, after [NewsLoader.load] gave [read]: soon when not one feed gave anything. It
 * has an entry for each feed, also for one that failed, so it is empty only when no feeds are chosen.
 */
internal fun newsRefreshMs(read: NewsByFeed): Long =
    if (read.isNotEmpty() && read.values.all { it.isEmpty() }) 60_000L else 30L * 60 * 1000

/**
 * The headlines of [feeds] in their own order, so a feed removed in Settings is gone at once. Null while there is
 * nothing to show and a feed is still unread ("Loading…"). [named] headlines also carry their feed's name.
 */
internal fun newsLists(
    feeds: List<NewsConfig.Feed>,
    news: NewsByFeed,
    named: Boolean = false,
): List<List<NewsFeed.Headline>>? {
  val lists = feeds.mapNotNull { feed -> news[feed.url]?.let { if (named) NewsSource.named(feed, it) else it } }
  return lists.takeIf { it.size == feeds.size || it.any { list -> list.isNotEmpty() } }
}
