/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.youtube

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject

/**
 * Network-only library reads for one account (no caching — see [YtLibraryCache]). A playlist or an artist that two pages
 * have is listed once, as their ids are the lists' row keys; a song may well be in a playlist twice.
 */
internal class YtLibraryApi(private val api: YtApiClient) {
  /** Shared by all calls, so two quick taps don't send twice as many. */
  private val factSlots = Semaphore(MAX_AT_ONCE)

  suspend fun myPlaylists(accountId: String): YtResult<List<YtPlaylist>> = collect<YtPlaylist> { token ->
    api.get(accountId, "playlists", mapOf(
        "part" to "snippet,contentDetails", "mine" to "true", "maxResults" to PAGE_SIZE, "pageToken" to token))
        .map(YtParsers::playlists)
  }.map { all -> all.distinctBy { it.id } }

  suspend fun playlistTracks(accountId: String, playlistId: String): YtResult<List<YtTrack>> = collect { token ->
    api.get(accountId, "playlistItems", mapOf(
        "part" to "snippet,contentDetails", "playlistId" to playlistId, "maxResults" to PAGE_SIZE, "pageToken" to token))
        .map(YtParsers::playlistItems)
  }

  /** YouTube Music likes (`LM`) when that playlist answers with items, else the channel's likes playlist. */
  suspend fun likedTracks(accountId: String): YtResult<List<YtTrack>> {
    val music = playlistTracks(accountId, MUSIC_LIKES)
    if (music is YtResult.Ok && music.value.isNotEmpty()) return music
    if (music is YtResult.Offline || music is YtResult.NeedsSignIn || music is YtResult.Resting) return music
    return relatedPlaylist(accountId, mapOf("mine" to "true"), "likes")
        .flatMap { id -> playlistTracks(accountId, id) }
  }

  suspend fun artists(accountId: String): YtResult<List<YtArtist>> = collect<YtArtist> { token ->
    api.get(accountId, "subscriptions", mapOf(
        "part" to "snippet", "mine" to "true", "maxResults" to PAGE_SIZE, "pageToken" to token))
        .map(YtParsers::subscriptions)
  }.map { all -> all.distinctBy { it.channelId } }

  suspend fun artistTracks(accountId: String, channelId: String): YtResult<List<YtTrack>> =
      relatedPlaylist(accountId, mapOf("id" to channelId), "uploads")
          .flatMap { id -> playlistTracks(accountId, id) }

  suspend fun identity(accountId: String): YtResult<YtAccount?> =
      api.get(accountId, "channels", mapOf("part" to "snippet", "mine" to "true")).map(YtParsers::channelIdentity)

  /**
   * Durations + embeddability, 50 ids per call and at most [MAX_AT_ONCE] calls at the same time: more could be "too many"
   * for Google. One failed call fails them all, with the answer of the first one that failed in the list's order; after
   * a failure no further call is started.
   */
  suspend fun videoFacts(accountId: String, videoIds: List<String>): YtResult<Map<String, YtVideoFacts>> = coroutineScope {
    val failed = AtomicBoolean(false)
    // Undispatched: the calls queue for their turn in the list's order.
    val calls = videoIds.distinct().chunked(MAX_IDS).map { batch ->
      async(start = CoroutineStart.UNDISPATCHED) {
        factSlots.withPermit {
          if (failed.get()) null else factsOf(accountId, batch).also { if (it !is YtResult.Ok) failed.set(true) }
        }
      }
    }
    var facts = emptyMap<String, YtVideoFacts>()
    for (call in calls) {
      when (val result = call.await()) {
        null -> Unit // not sent because another one failed: that one ends this loop
        is YtResult.Ok -> facts = facts + result.value
        else -> {
          coroutineContext.cancelChildren()
          return@coroutineScope result
        }
      }
    }
    YtResult.Ok(facts)
  }

  /** How many requests [videoFacts] needs for [videoIds]. */
  fun factRequests(videoIds: List<String>): Int = videoIds.distinct().chunked(MAX_IDS).size

  private suspend fun factsOf(accountId: String, batch: List<String>): YtResult<Map<String, YtVideoFacts>> =
      api.get(accountId, "videos", mapOf(
          "part" to "contentDetails,status", "id" to batch.joinToString(","), "maxResults" to PAGE_SIZE))
          .map(YtParsers::videoFacts)

  /** The first [size] items of a playlist: one page, the "mostly music" sample. */
  suspend fun playlistSample(accountId: String, playlistId: String, size: Int): YtResult<List<YtTrack>> =
      api.get(accountId, "playlistItems", mapOf(
          "part" to "snippet,contentDetails", "playlistId" to playlistId, "maxResults" to size.toString()))
          .map { YtParsers.playlistItems(it).items.take(size) }

  /** `snippet.categoryId` per video, 50 ids per call (1 unit each, the regular bucket, not search). */
  suspend fun videoCategories(accountId: String, videoIds: List<String>): YtResult<Map<String, String>> {
    var categories = emptyMap<String, String>()
    for (batch in videoIds.distinct().chunked(MAX_IDS)) {
      val result = api.get(accountId, "videos", mapOf(
          "part" to "snippet", "id" to batch.joinToString(","), "fields" to "items(id,snippet(categoryId))",
          "maxResults" to PAGE_SIZE))
      when (result) {
        is YtResult.Ok -> categories = categories + YtParsers.videoCategories(result.value)
        else -> return result.map { emptyMap() }
      }
    }
    return YtResult.Ok(categories)
  }

  /** One search.list call; [onSent] counts it against the budget once it reaches Google. */
  suspend fun search(accountId: String, query: String, onSent: () -> Unit): YtResult<List<YtTrack>> =
      api.get(accountId, "search", mapOf(
          "part" to "snippet", "type" to "video", "videoCategoryId" to MUSIC_CATEGORY,
          "videoEmbeddable" to "true", "videoSyndicated" to "true", "maxResults" to SEARCH_SIZE, "q" to query),
          onSent).map(YtParsers::searchResults)

  private suspend fun relatedPlaylist(accountId: String, selector: Map<String, String>, kind: String): YtResult<String> =
      api.get(accountId, "channels", mapOf("part" to "contentDetails") + selector).flatMap { json: JSONObject ->
        YtParsers.relatedPlaylist(json, kind)?.let { YtResult.Ok(it) } ?: YtResult.Failed(200, YtProblem.NOT_FOUND)
      }

  /** Follows nextPageToken up to [MAX_PAGES] pages. */
  private suspend fun <T> collect(fetch: suspend (String?) -> YtResult<YtPage<T>>): YtResult<List<T>> {
    var items = emptyList<T>()
    var token: String? = null
    repeat(MAX_PAGES) {
      when (val page = fetch(token)) {
        is YtResult.Ok -> {
          items = items + page.value.items
          token = page.value.nextPageToken ?: return YtResult.Ok(items)
        }
        else -> return page.map { emptyList() }
      }
    }
    return YtResult.Ok(items)
  }

  companion object {
    const val MUSIC_LIKES = "LM"
    private const val PAGE_SIZE = "50"
    private const val SEARCH_SIZE = "25"
    private const val MUSIC_CATEGORY = "10"
    private const val MAX_IDS = 50
    private const val MAX_AT_ONCE = 4
    /** 20 × 50 = 1000 items: bounds quota and memory for huge playlists. */
    private const val MAX_PAGES = 20
  }
}
