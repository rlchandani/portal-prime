/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.SystemClock
import android.util.Log
import android.view.View
import android.widget.TextView
import org.json.JSONObject

/** What one look at a photo screen found drawn. Yes, no and a text size only: never a text that is on it. */
internal data class DrawnFace(
    /** One of [FeatureEvidence.KINDS]. */
    val face: String,
    /** The large weather's text size in sp; null when it isn't drawn. */
    val largeWeatherSp: Int? = null,
    val highLow: Boolean = false,
    val photoDate: Boolean = false,
)

/**
 * What the photo screen really draws, for `GET /screensaver/drawn`; the settings only say what is switched on.
 *
 * The views are looked at when someone asks and once as the screen goes away, never while it draws. Kept in memory
 * only. [open], [Screen] and the look itself belong to the main thread; [read] may be called from any other.
 */
internal class FeatureEvidence(
    /** A look that failed as its screen went away; it must never reach the screensaver. */
    private val onLookFailed: (Exception) -> Unit = {},
    private val elapsedMs: () -> Long,
) {
  private data class Seen(val drawn: DrawnFace, val datedPhotos: Int, val atMs: Long)

  @Volatile private var seen: Seen? = null
  @Volatile private var live: Screen? = null

  /** A face starts: what an earlier one drew no longer counts. [look] is null while its window isn't showing. */
  fun open(look: (leaving: Boolean) -> DrawnFace?): Screen {
    seen = null
    return Screen(look)
  }

  /** One photo screen, from its face's start to its end. */
  inner class Screen(private val look: (leaving: Boolean) -> DrawnFace?) {
    private var datedPhotos = 0
    /** The photo on screen has a date that wasn't drawn yet when it was set. */
    private var dateWaiting = false

    fun resume() { live = this }

    /** The screen is about to be covered or closed: one last look. Later calls do nothing. */
    fun leave() {
      if (live !== this) return
      live = null
      try {
        lookNow(leaving = true)
      } catch (error: Exception) {
        onLookFailed(error)
      }
    }

    /** The caption was set for another photo. [dateDrawn] false means the date is there but covered, null means none. */
    fun photo(dateDrawn: Boolean?) {
      dateWaiting = dateDrawn == false
      if (dateDrawn == true) datedPhotos++
    }

    internal fun lookNow(leaving: Boolean): Boolean {
      val drawn = look(leaving) ?: return false
      if (drawn.photoDate && dateWaiting) {
        dateWaiting = false
        datedPhotos++
      }
      seen = Seen(drawn, datedPhotos, elapsedMs())
      return true
    }
  }

  /**
   * The answer. [onMain] runs the look on the main thread and returns what it returned, or false when it didn't finish
   * in time; the last look then stands, with its age. It isn't called when no photo screen is up.
   */
  fun read(onMain: (() -> Boolean) -> Boolean): JSONObject {
    val now = live != null && onMain { live?.lookNow(leaving = false) ?: false }
    val s = seen ?: return JSONObject().put(STATE, "unknown")
    return JSONObject()
        .put(STATE, if (now) "now" else "earlier")
        .put("ageSeconds", (elapsedMs() - s.atMs).coerceAtLeast(0L) / 1000L)
        .put("face", s.drawn.face)
        .put("largeWeather", s.drawn.largeWeatherSp != null)
        .put("largeWeatherSp", s.drawn.largeWeatherSp ?: JSONObject.NULL)
        .put("highLow", s.drawn.highLow)
        .put("photoDate", s.drawn.photoDate)
        .put("photosWithDate", s.datedPhotos)
  }

  companion object {
    /** The app's one record. */
    val shared = FeatureEvidence(
        onLookFailed = { Log.w("ImmortalFleet", "could not take the photo screen's last look", it) },
        elapsedMs = { SystemClock.elapsedRealtime() })

    private const val STATE = "state"
    /** Split glance's own panel, which replaces the face. */
    const val SPLIT = "split-glance"
    /** The photo screen is up with its face hidden or behind something: the night photo, a web page, the dashboard. */
    const val HIDDEN = "hidden"
    private const val OTHER = "other"
    private val FACES = FaceCatalog.entries.map { it.id }.toSet() + setOf("none", "flip-night")
    val KINDS: Set<String> = FACES + setOf(SPLIT, HIDDEN, OTHER)

    /** A face's own id when it is a built-in one; anything else is only "other". */
    fun kind(faceId: String): String = if (faceId in FACES) faceId else OTHER
  }
}

/** Whether a view is on screen. Main thread; read only. */
internal object DrawnViews {
  /** Visible up to the window, and not faded out by itself or anything around it. */
  fun shown(view: View?): Boolean {
    if (view == null || !view.isShown) return false
    var v: View? = view
    while (v != null) {
      if (v.alpha <= 0f) return false
      v = v.parent as? View
    }
    return true
  }

  /** [shown], laid out, and with something written in it. */
  fun text(view: TextView?): Boolean =
      view != null && view.width > 0 && view.height > 0 && !view.text.isNullOrBlank() && shown(view)

  /** False when [root]'s window isn't up. A screen that is [leaving] may have just lost its window's visibility. */
  fun windowUp(root: View, leaving: Boolean): Boolean =
      root.isAttachedToWindow && (leaving || root.windowVisibility == View.VISIBLE)

  /** [view]'s text size as the setting's own unit, whole sp. */
  fun sp(view: TextView, scaledDensity: Float): Int =
      Math.round(view.textSize / (if (scaledDensity > 0f) scaledDensity else 1f))
}
