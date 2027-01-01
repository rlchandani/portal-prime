/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log

/**
 * One re-read of a photo source. Not [complete]: some subfolder or page could not be read. [day]: the library is bigger
 * than [limit] and these are the photos of that day ([PhotoTurns]).
 */
internal data class PhotoListing(val items: List<MediaItem>, val complete: Boolean = true, val day: Long? = null,
    val limit: Int = Int.MAX_VALUE) {
  /**
   * Whether photos that aren't listed go, in a deck showing the turns of day [shown] (null: none yet). Another day's
   * do also when a folder was unreadable: only adding would grow the deck every day.
   */
  fun replaces(shown: Long?): Boolean = complete || (day != null && day != shown)
}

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
    var day: Long? = null
    val skipped = { complete = false }
    val turn = { today: Long -> day = today }
    val items = when (source) {
      is PhotoFrameSource.Folder ->
          if (LocalMedia.isAccessible(source.path)) LocalMedia.enumerateInTurns(source.path, source.includeVideo,
              onSkipped = skipped, onTurn = turn)
          else null
      is PhotoFrameSource.Immich ->
          ImmichSource.listInTurns(source.url, source.key, source.albumId, source.includeVideo, onSkipped = skipped, onTurn = turn)
              ?.map { MediaItem(it.url, it.isVideo) }
      is PhotoFrameSource.WebDav ->
          DavSource.listMedia(source.url, source.user, source.pass, source.includeVideo, onSkipped = skipped)
              ?.map { MediaItem(it.url, it.isVideo) }
      is PhotoFrameSource.Smb -> listSmb(source, skipped, turn)
      else -> null
    }
    if (items == null) Log.w(TAG, "photo list refresh: ${source.setupKey} could not be read; keeping the current photos")
    val limit = when (source) {
      is PhotoFrameSource.Folder -> PhotoTurns.FOLDER_PHOTOS
      is PhotoFrameSource.Smb -> PhotoTurns.SHARE_PHOTOS
      is PhotoFrameSource.Immich -> PhotoTurns.IMMICH_PHOTOS
      else -> Int.MAX_VALUE
    }
    return items?.let { PhotoListing(it, complete, day, limit) }
  }

  /** Whether [source] can be read and has something to show; looks no further than the first of it (blocking). */
  fun hasPhotos(source: PhotoFrameSource, widthPx: Int, heightPx: Int): Boolean = when (source) {
    is PhotoFrameSource.Folder -> LocalMedia.isAccessible(source.path) &&
        LocalMedia.enumerate(source.path, source.includeVideo, max = 1).isNotEmpty()
    is PhotoFrameSource.SharedAlbum -> !RemoteAlbum.fetch(source.url, widthPx, heightPx)?.photoUrls.isNullOrEmpty()
    is PhotoFrameSource.Immich ->
        !ImmichSource.listMedia(source.url, source.key, source.albumId, source.includeVideo, cap = 1).isNullOrEmpty()
    is PhotoFrameSource.WebDav ->
        !DavSource.listMedia(source.url, source.user, source.pass, source.includeVideo, cap = 1).isNullOrEmpty()
    is PhotoFrameSource.Smb -> {
      val smb = SmbSource(host = source.host, shareName = source.share, basePath = source.path,
          user = source.user, password = source.pass)
      try { smb.connect() && smb.listImages(cap = 1).isNotEmpty() } finally { smb.close() }
    }
    PhotoFrameSource.DefaultFeed, is PhotoFrameSource.WebPage -> false
  }

  /** Its own connection: the frame's may be reading a photo, and an idle one may have been dropped by the server. */
  private fun listSmb(source: PhotoFrameSource.Smb, onSkipped: () -> Unit, onTurn: (Long) -> Unit): List<MediaItem>? {
    val smb = SmbSource(host = source.host, shareName = source.share, basePath = source.path,
        user = source.user, password = source.pass)
    return try {
      if (smb.connect()) smb.listInTurnsOrNull(onSkipped = onSkipped, onTurn = onTurn)?.map { MediaItem(it, isVideo = false) } else null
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
   * in the source) stay. An incomplete listing keeps the photos it doesn't list while there is room, unless it
   * brings another day's turns than [day], the one [current] shows ([PhotoListing.replaces]).
   */
  fun merged(current: List<MediaItem>, fresh: PhotoListing?, shuffle: Boolean, pinned: Set<String> = emptySet(),
      shown: Int = -1, day: Long? = null,
      shuffler: (List<MediaItem>) -> List<MediaItem> = { it.shuffled() }): List<MediaItem>? {
    if (fresh == null || fresh.items.isEmpty()) return null
    val listed = fresh.items.toHashSet()
    val known = current.toHashSet()
    val unlisted = if (fresh.replaces(day)) emptySet<MediaItem>() else
        current.filterNot { it in listed || it.path in pinned }.take(maxOf(0, fresh.limit - fresh.items.size)).toHashSet()
    fun survives(item: MediaItem) = item in listed || item.path in pinned || item in unlisted
    val survivors = current.filter(::survives)
    val next = if (shuffle) {
      val at = current.take(shown + 1).count(::survives)
      survivors.take(at) + shuffler(fresh.items.filterNot { it in known }) + survivors.drop(at)
    } else fresh.items + survivors.filterNot { it in listed }
    return next.takeIf { it != current }
  }

  /** The engine's photos: what its page holds, every photo listed so far, and the listed ones that are junk. */
  class EngineDeck(val pool: List<String>, val known: Set<String>, val junk: Set<String> = emptySet(),
      /** The day whose turns these are, if any. */
      val day: Long? = null)

  /** A change to ask the page for. Which photos it then holds is the page's answer ([pageDeck]). */
  class EngineUpdate(val removed: List<String>,
      /** New photos, then those whose day it is: next in the queue. */
      val front: PhotoFrameDeck.EnginePool,
      /** Listed photos the page has room for, at the end of the queue. */
      val back: PhotoFrameDeck.EnginePool, val known: Set<String>, val junk: Set<String>, val day: Long? = null) {
    val changed: Boolean get() = removed.isNotEmpty() || front.urls.isNotEmpty() || back.urls.isNotEmpty()

    fun deck(held: List<String>) = EngineDeck(held, known, junk, day)
  }

  /**
   * The engine shows at most [cap] photos of a source, so only a change inside that pool matters to it, and a pool
   * with room is filled from the source. Null keeps everything: the read failed, or nothing would be left to show.
   * [select] turns items into the engine's URLs, dropping junk ([PhotoFrameDeck.enginePool]). On a new day ([today],
   * null: this source has no turns here) a frame that kept running goes on to the next photos of a folder that has
   * more than [cap] ([PhotoTurns.inTurn]).
   */
  fun engineUpdate(deck: EngineDeck, fresh: PhotoListing?, url: (MediaItem) -> String,
      select: (List<MediaItem>) -> PhotoFrameDeck.EnginePool, cap: Int = PhotoFrameDeck.ENGINE_MAX_PHOTOS,
      today: Long? = null, shuffler: (List<MediaItem>) -> List<MediaItem> = { it.shuffled() }): EngineUpdate? {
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
    val replaces = fresh.replaces(deck.day)
    // Of a library bigger than the frame takes, [fresh] is already the day's part.
    val turn = today?.let { fresh.day ?: it }?.takeIf { deck.day != it && photos.size > cap }
        ?.let { day -> PhotoTurns.inTurn(photos.entries.toList(), cap, day) { it.value.path }.mapTo(HashSet()) { it.key } }
    val removed = if (turn != null) deck.pool.filterNot { it in turn }
        else if (replaces) deck.pool.filterNot { it in photos } else emptyList()
    val arrived = pick(photos.filterKeys { it !in deck.known && (fresh.day == null || turn == null || it in turn) }, cap)
    // The day's photos come next too, after the new ones: a Filmstrip is dealt once and takes new photos only from the front.
    val turned = if (turn == null) PhotoFrameDeck.EnginePool(emptyList(), HashMap()) else pick(
        photos.filterKeys { it in turn && it in deck.known && it !in deck.pool && it !in junk },
        cap - (deck.pool.size - removed.size) - arrived.urls.size)
    val front = PhotoFrameDeck.EnginePool(arrived.urls + turned.urls, HashMap(arrived.dims + turned.dims))
    val taken = deck.pool.toHashSet().apply { addAll(front.urls) }
    val survivors = deck.pool.size - removed.size
    val back = if (turn != null) PhotoFrameDeck.EnginePool(emptyList(), HashMap())
        else pick(photos.filterKeys { it !in taken && it !in junk }, cap - survivors - front.urls.size)
    if (survivors + front.urls.size + back.urls.size == 0) return null
    val known = if (replaces) photos.keys.toHashSet() else deck.known + photos.keys
    return EngineUpdate(removed, front, back, known, junk.filterTo(HashSet()) { it in known },
        fresh.day ?: if (turn != null) today else deck.day)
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
