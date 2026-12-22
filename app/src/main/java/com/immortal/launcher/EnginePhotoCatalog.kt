/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * The photos one engine page may ask for, by index. The page names photos by index, so the list only grows: new
 * photos join at the end, and deleted ones keep their number. Main extends it; request threads read it.
 */
internal class EnginePhotoCatalog(initial: List<String>, private val owner: Long) {
  private class Snapshot(val urls: List<String>, owner: Long) {
    val index = HashMap<String, Int>(urls.size).also { urls.forEachIndexed { i, u -> it.putIfAbsent(u, i) } }
    val local = EngineLocalPhotoRequests(urls, owner)
    val remote = EngineRemotePhotoRequests(urls, owner)
  }

  @Volatile private var now = Snapshot(initial.toList(), owner)
  val local: EngineLocalPhotoRequests get() = now.local
  val remote: EngineRemotePhotoRequests get() = now.remote

  /** A live view for readers that resolve an index themselves. */
  val urls: List<String> = object : AbstractList<String>() {
    override val size: Int get() = now.urls.size
    override fun get(index: Int): String = now.urls[index]
  }

  fun extend(photos: List<String>) {
    val fresh = photos.distinct().filterNot { it in now.index }
    if (fresh.isNotEmpty()) now = Snapshot(now.urls + fresh, owner)
  }

  fun indexOf(url: String): Int? = now.index[url]
}
