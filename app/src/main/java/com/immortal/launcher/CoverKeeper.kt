/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.graphics.Bitmap

/**
 * The prepared cover of the song that plays, so that a pause or a jump within the song doesn't make it again and the
 * same picture stays the same object: whoever shows it needs to draw nothing. Only one is kept, and it is never
 * recycled, because others may still show it.
 */
internal class CoverKeeper(private val prepare: (Bitmap) -> Bitmap) {
  data class Song(val source: String, val mediaId: String, val title: String, val artist: String, val album: String)

  private class Kept(val song: Song, val width: Int, val height: Int, val points: List<Int>, val cover: Bitmap)

  private var kept: Kept? = null

  /** [raw] made ready to show. Asking the player gives a new copy of its picture each time, also of the same one. */
  @Synchronized fun of(song: Song, raw: Bitmap): Bitmap {
    // Many players send the new title with the old cover and correct it a moment later: the song alone isn't enough.
    val points = sample(raw) ?: return prepare(raw).also { kept = null }
    kept?.takeIf {
      it.song == song && it.width == raw.width && it.height == raw.height && it.points == points && !it.cover.isRecycled
    }?.let { return it.cover }
    return prepare(raw).also { kept = Kept(song, raw.width, raw.height, points, it) }
  }

  /** The session ended. */
  @Synchronized fun clear() { kept = null }

  /** Colours at [GRID] x [GRID] places all over the picture; null when it can't be read (it lives in graphics memory). */
  private fun sample(b: Bitmap): List<Int>? = runCatching {
    List(GRID * GRID) { i ->
      b.getPixel((2 * (i % GRID) + 1) * b.width / (2 * GRID), (2 * (i / GRID) + 1) * b.height / (2 * GRID))
    }
  }.getOrNull()

  private companion object {
    const val GRID = 8
  }
}
