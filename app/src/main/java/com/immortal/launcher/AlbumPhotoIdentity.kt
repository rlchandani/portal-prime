/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Which photo a shared album's link stands for. These links are signed and expire, so the same photo can come with
 * another link at every read. Pure.
 */
internal object AlbumPhotoIdentity {
  /** What a re-read album means for the engine that is showing it. */
  sealed class Change {
    /** Nothing could be read: keep what is shown. */
    object Unread : Change()
    /** The same photos: the newest link of each, by the link the engine knows it by. */
    class SamePhotos(val links: Map<String, String>) : Change()
    /** Another set of photos, or it can't be told. */
    object OtherPhotos : Change()
  }

  /** A shorter token is not taken for a file's own checksum. */
  private const val MIN_TOKEN = 20

  /** Null when the provider is unknown or the link isn't shaped as expected: then only the same link is the same photo. */
  fun of(link: String): String? {
    if (!link.startsWith("https://")) return null
    val address = link.removePrefix("https://").substringBefore('#')
    val host = address.substringBefore('/').lowercase()
    val path = address.substringAfter('/', "").substringBefore('?')
    return when {
      // /<kind>/<checksum of the file>/<name>?<signature, expiry, request>. The host is only the server of the day.
      host.endsWith(".icloud-content.com") ->
          path.takeIf { it.split('/').getOrElse(1) { "" }.length >= MIN_TOKEN }?.let { "icloud:$it" }
      // The size asked for comes after the token.
      host == "lh3.googleusercontent.com" ->
          path.substringBefore('=').takeIf { it.length >= MIN_TOKEN }?.let { "google:$it" }
      else -> null
    }
  }

  /** [current] are the links the engine started with, [fresh] what the album gives now. */
  fun change(current: List<String>, fresh: List<String>, sameHeaders: Boolean): Change {
    if (fresh.isEmpty()) return Change.Unread
    if (!sameHeaders) return Change.OtherPhotos
    val known = current.toSet()
    val now = fresh.toSet()
    if (known == now) return Change.SamePhotos(known.associateWith { it })
    val before = byIdentity(known) ?: return Change.OtherPhotos
    val after = byIdentity(now) ?: return Change.OtherPhotos
    if (before.keys != after.keys) return Change.OtherPhotos
    return Change.SamePhotos(before.entries.associate { (photo, link) -> link to after.getValue(photo) })
  }

  /** Null when two links would be one photo: two photos are never taken for one. */
  private fun byIdentity(links: Set<String>): Map<String, String>? {
    val photos = LinkedHashMap<String, String>(links.size * 2)
    for (link in links) if (photos.put(of(link) ?: link, link) != null) return null
    return photos
  }
}

/**
 * The newest link of each photo one engine shows. The engine goes on calling a photo by its first link, so its page,
 * its downloaded copies and its face hints stay; only a download asks for the newest. Main renews, workers read.
 */
internal class AlbumLinks {
  @Volatile private var links: Map<String, String> = emptyMap()
  private var photos = 0
  private var bytes = 0L

  fun newest(url: String): String = links[url] ?: url

  /** How many photos have another link than before. */
  fun renew(newest: Map<String, String>): Int {
    val moved = newest.count { (name, link) -> newest(name) != link }
    links = newest.toMap()
    return moved
  }

  @Synchronized fun downloaded(size: Long) { photos++; bytes += size }

  /** What was downloaded since the last call, for the log: counts only. */
  @Synchronized fun takeTraffic(): String =
      "$photos photos, ${bytes / 1024} KB downloaded since the last read".also { photos = 0; bytes = 0L }
}
