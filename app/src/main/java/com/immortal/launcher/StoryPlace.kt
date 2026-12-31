/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context

/** The paragraph being read aloud stands out and stays in view. Off by default and per Portal. */
internal object StoryPlaceConfig {
  private const val PREFS = "immortal_story_place"
  private const val KEY_ENABLED = "enabled"

  data class Settings(val enabled: Boolean = false)

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  fun load(c: Context): Settings = Settings(prefs(c).getBoolean(KEY_ENABLED, false))

  fun setEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_ENABLED, on).apply()
}

/**
 * One reading of a story: what the voice gets, and which paragraph it is at. It is fed with the voice's answers. Those of
 * another reading, and any that come after the end, change nothing.
 *
 * @param voice names this reading; no other one has the same.
 * @param byParagraph false hands the whole story over in one piece, and no paragraph is known.
 */
internal class StoryPlace(private val voice: String, story: Stories.Story, private val byParagraph: Boolean) {
  enum class Done { IGNORED, MORE_TO_COME, FINISHED }

  /** In reading order. The title goes with the first paragraph, so there is no pause of its own after it. */
  val pieces: List<String> =
      if (byParagraph) story.paragraphs.mapIndexed { i, text -> if (i == 0) story.title + ". " + text else text }
      else listOf(story.title + ". " + story.paragraphs.joinToString(" "))

  private var at = -1
  private var over = false

  /** The paragraph being read; null before the first, after the end and for a story in one piece. */
  val paragraph: Int? get() = at.takeIf { byParagraph && !over && it >= 0 }

  fun id(piece: Int): String = if (byParagraph) "$voice-$piece" else voice

  private fun indexOf(answer: String): Int = if (over) -1 else pieces.indices.indexOfFirst { this.id(it) == answer }

  /** False for an answer that is too late or not ours. */
  fun started(id: String): Boolean {
    val piece = indexOf(id)
    if (piece < 0 || piece < at) return false
    at = piece
    return true
  }

  fun done(id: String): Done {
    val piece = indexOf(id)
    if (piece < 0) return Done.IGNORED
    if (piece < pieces.lastIndex) return Done.MORE_TO_COME
    over = true
    return Done.FINISHED
  }

  /** One piece failed or was stopped: that ends the whole reading. False for an answer that is not ours. */
  fun ended(id: String): Boolean {
    if (indexOf(id) < 0) return false
    over = true
    return true
  }

  companion object {
    /**
     * Where to scroll so that a paragraph of [height] at [top] can be read, or null when all of it is in view already.
     * It gets some room above it, less when it is so tall that it needs the room itself.
     */
    fun scrollTo(top: Int, height: Int, now: Int, viewport: Int, max: Int): Int? {
      if (viewport <= 0 || (top >= now && top + height <= now + viewport)) return null
      val above = (viewport - height).coerceIn(0, viewport / 6)
      return (top - above).coerceIn(0, max.coerceAtLeast(0)).takeIf { it != now }
    }
  }
}
