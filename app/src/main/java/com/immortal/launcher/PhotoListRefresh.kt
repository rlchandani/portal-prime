/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log

/** One re-read of a photo source. Not [complete]: some subfolder or page could not be read. */
internal data class PhotoListing(val items: List<MediaItem>, val complete: Boolean = true)

/**
 * Re-reads a running frame's photo list (blocking: call on the photo source worker). Shared albums keep their own
 * path in [PhotoFrameController], since their signed URLs are re-minted too.
 */
internal object PhotoSourceListing {
  private const val TAG = "ImmortalDream"

  fun refreshes(source: PhotoFrameSource): Boolean = source is PhotoFrameSource.Folder ||
      source is PhotoFrameSource.Immich || source is PhotoFrameSource.WebDav || source is PhotoFrameSource.Smb

  /** Null when the source could not be read at all. */
  fun list(source: PhotoFrameSource): PhotoListing? {
    var complete = true
    val skipped = { complete = false }
    val items = when (source) {
      is PhotoFrameSource.Folder ->
          if (LocalMedia.isAccessible(source.path)) LocalMedia.enumerateInTurns(source.path, source.includeVideo, onSkipped = skipped)
          else null
      is PhotoFrameSource.Immich ->
          ImmichSource.listInTurns(source.url, source.key, source.albumId, source.includeVideo, onSkipped = skipped)
              ?.map { MediaItem(it.url, it.isVideo) }
      is PhotoFrameSource.WebDav ->
          DavSource.listMedia(source.url, source.user, source.pass, source.includeVideo, onSkipped = skipped)
              ?.map { MediaItem(it.url, it.isVideo) }
      is PhotoFrameSource.Smb -> listSmb(source, skipped)
      else -> null
    }
    if (items == null) Log.w(TAG, "photo list refresh: ${source.setupKey} could not be read; keeping the current photos")
    return items?.let { PhotoListing(it, complete) }
  }

  /** Its own connection: the frame's may be reading a photo, and an idle one may have been dropped by the server. */
  private fun listSmb(source: PhotoFrameSource.Smb, onSkipped: () -> Unit): List<MediaItem>? {
    val smb = SmbSource(host = source.host, shareName = source.share, basePath = source.path,
        user = source.user, password = source.pass)
    return try {
      if (smb.connect()) smb.listInTurnsOrNull(onSkipped = onSkipped)?.map { MediaItem(it, isVideo = false) } else null
    } finally {
      smb.close()
    }
  }
}

/** How a re-read photo list joins the deck that is playing. Pure. */
internal object PhotoListRefresh {
  /**
   * The deck to play from now on, or null to keep [current]: the read failed, found nothing, or changed nothing.
   * A shuffled deck keeps its order and shows the new photos next, right after [shown] (the index last on screen,
   * -1 before the first); an unshuffled one takes the source's order. [pinned] paths (shared from a phone, so not
   * in the source) stay, and an incomplete listing only adds.
   */
  fun merged(current: List<MediaItem>, fresh: PhotoListing?, shuffle: Boolean, pinned: Set<String> = emptySet(),
      shown: Int = -1, shuffler: (List<MediaItem>) -> List<MediaItem> = { it.shuffled() }): List<MediaItem>? {
    if (fresh == null || fresh.items.isEmpty()) return null
    val listed = fresh.items.toHashSet()
    val known = current.toHashSet()
    fun survives(item: MediaItem) = !fresh.complete || item in listed || item.path in pinned
    val survivors = current.filter(::survives)
    val next = if (shuffle) {
      val at = current.take(shown + 1).count(::survives)
      survivors.take(at) + shuffler(fresh.items.filterNot { it in known }) + survivors.drop(at)
    } else fresh.items + survivors.filterNot { it in listed }
    return next.takeIf { it != current }
  }

  /** The engine's photos: what its page holds, every photo listed so far, and the listed ones that are junk. */
  class EngineDeck(val pool: List<String>, val known: Set<String>, val junk: Set<String> = emptySet())

  /** A change to ask the page for. Which photos it then holds is the page's answer ([pageDeck]). */
  class EngineUpdate(val removed: List<String>,
      /** New photos, next in the queue. */
      val front: PhotoFrameDeck.EnginePool,
      /** Listed photos the page has room for, at the end of the queue. */
      val back: PhotoFrameDeck.EnginePool, val known: Set<String>, val junk: Set<String>) {
    val changed: Boolean get() = removed.isNotEmpty() || front.urls.isNotEmpty() || back.urls.isNotEmpty()

    fun deck(held: List<String>) = EngineDeck(held, known, junk)
  }

  /**
   * The engine shows at most [cap] photos of a source, so only a change inside that pool matters to it, and a pool
   * with room is filled from the source. Null keeps everything: the read failed, or nothing would be left to show.
   * [select] turns items into the engine's URLs, dropping junk ([PhotoFrameDeck.enginePool]).
   */
  fun engineUpdate(deck: EngineDeck, fresh: PhotoListing?, url: (MediaItem) -> String,
      select: (List<MediaItem>) -> PhotoFrameDeck.EnginePool, cap: Int = PhotoFrameDeck.ENGINE_MAX_PHOTOS,
      shuffler: (List<MediaItem>) -> List<MediaItem> = { it.shuffled() }): EngineUpdate? {
    val photos = fresh?.items.orEmpty().filterNot { it.isVideo }.associateByTo(LinkedHashMap(), url)
    if (fresh == null || photos.isEmpty()) return null
    val junk = HashSet(deck.junk)
    fun pick(from: Map<String, MediaItem>, room: Int): PhotoFrameDeck.EnginePool {
      val urls = ArrayList<String>()
      val dims = HashMap<String, Pair<Int, Int>>()
      var left = shuffler(from.values.toList())
      while (urls.size < room && left.isNotEmpty()) {
        val asked = left.take(room - urls.size)
        left = left.drop(asked.size)
        val good = select(asked)
        urls += good.urls
        dims += good.dims
        val kept = good.urls.toHashSet()
        asked.map(url).filterNotTo(junk) { it in kept }
      }
      return PhotoFrameDeck.EnginePool(urls, dims)
    }
    val removed = if (fresh.complete) deck.pool.filterNot { it in photos } else emptyList()
    val front = pick(photos.filterKeys { it !in deck.known }, cap)
    val taken = deck.pool.toHashSet().apply { addAll(front.urls) }
    val survivors = deck.pool.size - removed.size
    val back = pick(photos.filterKeys { it !in taken && it !in junk }, cap - survivors - front.urls.size)
    if (survivors + front.urls.size + back.urls.size == 0) return null
    val known = if (fresh.complete) photos.keys.toHashSet() else deck.known + photos.keys
    return EngineUpdate(removed, front, back, known, junk.filterTo(HashSet()) { it in known })
  }

  /** The photos the page says it holds: a JSON list of indices into [photos]. Null when it took nothing. */
  fun pageDeck(answer: String?, photos: List<String>): List<String>? = runCatching {
    val ids = org.json.JSONArray(answer ?: return null)
    (0 until ids.length()).map { photos[ids.getInt(it)] }
  }.getOrNull()?.takeIf { it.isNotEmpty() }

  /** Where the photo at [index] of [old] sits in [new]; if it is gone, its nearest earlier neighbour (-1: start over). */
  fun <T> rebase(old: List<T>, index: Int, new: List<T>): Int {
    val at = HashMap<T, Int>(new.size)
    new.forEachIndexed { i, item -> at.putIfAbsent(item, i) }
    for (i in minOf(index, old.lastIndex) downTo 0) at[old[i]]?.let { return it }
    return -1
  }
}
