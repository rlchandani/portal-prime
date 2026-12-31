/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import com.immortal.launcher.youtube.YtTrack as YtDataTrack

/** Play and Shuffle on Recently played. Off by default and per Portal; its Settings row comes later. */
internal object RecentPlayAllConfig {
  internal const val PREFS = "immortal_recent_play_all"
  private const val KEY_ENABLED = "enabled"

  data class Settings(val enabled: Boolean = false)

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  fun load(c: Context): Settings = Settings(prefs(c).getBoolean(KEY_ENABLED, false))

  fun setEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_ENABLED, on).apply()

  /**
   * Reads the switch, then runs [loadRows] (the saved history), off the main thread: the tab knows whether its heading
   * has buttons before it has a row to show, so they never push the songs down under a finger.
   */
  fun loadBefore(c: Context, loadRows: () -> Unit) {
    load(c)
    loadRows()
  }
}

/** The heading's buttons on Recently played: the same pair as on a playlist and Liked songs. */
internal object RecentPlayAll {
  data class Button(val label: String, val style: MusicPillStyle, val glyph: MusicV3Glyph, val run: () -> Unit)

  /**
   * None while the switch is off or nothing was played. [listing] is what the tab shows: a tap hands over that list,
   * so songs moving to the top of the history while they play never change what was started.
   */
  fun buttons(
      on: Boolean,
      listing: List<MusicPlay>,
      playAll: (list: List<YtDataTrack>, label: String, shuffle: Boolean) -> Unit,
  ): List<Button> {
    if (!on || listing.isEmpty()) return emptyList()
    val start = { shuffle: Boolean -> playAll(listing.map { it.toDataTrack() }, MUSIC_RECENT_LABEL, shuffle) }
    return listOf(
        Button("Play", MusicPillStyle.SOLID, MusicV3Glyph.PLAY) { start(false) },
        Button("Shuffle", MusicPillStyle.QUIET, MusicV3Glyph.SHUFFLE) { start(true) })
  }

  /** Estimated widths, so [MusicStageHeading] can move the [buttons] under the title. */
  fun widths(buttons: List<Button>, dims: MusicStageDims, fontScale: Float): List<Double> =
      buttons.map { MusicPillFit.pill(it.label, dims, glyph = true, fontScale = fontScale) }
}
