/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.ComponentName
import android.content.Context
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Persisted home-screen widget placements owned by Immortal's home grid. */
object HomeWidgetStore {

  private const val PREFS = "immortal_home_widgets"
  private const val KEY = "widgets"
  // Home resumes still read the current preference; reuse only unchanged placement JSON.
  // The shared list is read-only so an editor cannot mutate another consumer's snapshot.
  private val placementSnapshot = ParsedLayoutSnapshot<List<HomeWidget>>(emptyList(), { raw ->
    java.util.Collections.unmodifiableList(deserialize(raw))
  })

  data class HomeWidget(
      val appWidgetId: Int = 0,
      val providerPackage: String = "",
      val providerClass: String = "",
      val spanX: Int = DEFAULT_SPAN_X,
      val spanY: Int = DEFAULT_SPAN_Y,
      val kind: String = KIND_APP_WIDGET,
      val customId: String = "",
      // Old dashboard spans were presentation hints. New user size choices are exact.
      val explicitSize: Boolean = false,
      /** Saved free-placement slot; null = auto-arranged in order (every pre-2026-11-06 layout). */
      val slot: Slot? = null,
  ) {
    val provider: ComponentName
      get() = ComponentName(providerPackage, providerClass)

    val key: String
      get() = if (kind == KIND_APP_WIDGET) "widget:$appWidgetId" else "custom:$customId"

    val isAppWidget: Boolean
      get() = kind == KIND_APP_WIDGET
  }

  /**
   * A widget's saved position on the 2-row × 4-column Home grid: [page] ≥ 0, [column] 0–3 and
   * slot [row] 0–1 (one slot row = two half-rows of the underlying grid).
   */
  data class Slot(val page: Int, val column: Int, val row: Int) {
    val valid: Boolean get() = page >= 0 && column in 0..3 && row in 0..1
  }

  const val KIND_APP_WIDGET = "appwidget"
  const val KIND_WEATHER = "weather"
  const val KIND_WORLD_CLOCK = "world_clock"
  /** The same clocks as [KIND_WORLD_CLOCK] as a grid of digital times ([DigitalWorldClockWidget]). */
  const val KIND_WORLD_CLOCK_DIGITAL = "world_clock_digital"
  const val KIND_TIMERS = "timers"
  const val KIND_CALENDAR = "calendar"
  const val KIND_ALARM = "alarm"
  const val KIND_CRYPTO = "crypto"
  const val KIND_TODO = "todo"
  const val KIND_ROUTINES = "routines"
  /** Chores & stars for kids ([ChoresHomeWidget]); household-wide, managed from the phone. */
  const val KIND_CHORES = "chores"
  /** Hearthpane Calling: favourite rooms as faces, missed calls, one tap to call. */
  const val KIND_CALLS = "calls"
  const val KIND_NEWS = "news"
  const val KIND_STOCKS = "stocks"
  const val KIND_OPTIONS = "options"
  /** Followed teams' games (Jarvis personalization, slice 3): offered only while "learn from conversations" is on. */
  const val KIND_SPORTS = "sports"
  const val KIND_HA = "ha"
  // The former fixed dashboard cards — now regular widgets (addable/removable). Only the
  // greeting card stays permanent chrome.
  const val KIND_TODAY = "today"
  const val KIND_QUICK_CONTROLS = "quick_controls"
  const val KIND_PHOTO_MEMORY = "photo_memory"
  /** Guest-facing Wi-Fi join QR; reads the Guest card network ([WifiHomeWidget]). */
  const val KIND_WIFI = "wifi"

  /** The nearest saved countdowns ([CountdownHomeWidget]); only ever added by hand. */
  const val KIND_COUNTDOWN = "countdown"

  /** A bundled quiz question for each day ([QuestionHomeWidget]); only ever added by hand. */
  const val KIND_QUESTION = "question"

  const val DEFAULT_SPAN_X = 2
  const val DEFAULT_SPAN_Y = 2
  const val MAX_SPAN = 4

  // One-time migration: layouts saved before KIND_TODAY/QUICK/MEMORY existed had those cards as
  // permanent chrome — inject them (Today on top, Quick + Memory after) so nothing visibly
  // disappears on update. New installs seed them too; users can now delete them.
  private const val KEY_DASH_MIGRATED = "dashboard_cards_migrated"

  fun migrateDashboardCards(context: Context) {
    // Called from Home's first composition: once migrated this is a flag read, never a wait on the lock.
    if (context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_DASH_MIGRATED, false)) return
    migrateDashboardCardsLocked(context)
  }

  private fun migrateDashboardCardsLocked(context: Context) = synchronized(RemoteCompanionStore.mutationLock) {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    if (prefs.getBoolean(KEY_DASH_MIGRATED, false)) return@synchronized
    val current = load(context)
    val migrated =
        listOf(custom(KIND_TODAY, spanX = 2, spanY = 1, explicitSize = false)) +
            current +
            listOf(
                custom(KIND_QUICK_CONTROLS, spanX = 2, spanY = 1, explicitSize = false),
                custom(KIND_PHOTO_MEMORY, spanX = 2, spanY = 1, explicitSize = false))
    save(context, migrated)
    prefs.edit().putBoolean(KEY_DASH_MIGRATED, true).apply()
  }

  // One-time migration (1.252): the Home Assistant widget's only job became opening Home Control,
  // which now has its own header button — drop it from saved layouts once. It stays in the widget
  // picker, and a household that adds it back keeps it (the flag is set on every install).
  private const val KEY_HA_DROPPED = "ha_widget_dropped"

  fun dropHomeAssistantWidgetOnce(context: Context) {
    // As above: after the one-time drop, Home's first composition never waits on the lock.
    if (context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_HA_DROPPED, false)) return
    dropHomeAssistantWidgetLocked(context)
  }

  private fun dropHomeAssistantWidgetLocked(context: Context) = synchronized(RemoteCompanionStore.mutationLock) {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    if (prefs.getBoolean(KEY_HA_DROPPED, false)) return@synchronized
    val current = load(context)
    val kept = withoutHomeAssistant(current)
    if (kept.size != current.size) save(context, kept)
    prefs.edit().putBoolean(KEY_HA_DROPPED, true).apply()
  }

  /** [widgets] without Home Assistant widgets; everything else keeps its slot and size. */
  fun withoutHomeAssistant(widgets: List<HomeWidget>): List<HomeWidget> = widgets.filter { it.kind != KIND_HA }

  /** iOS-style size cycle for a left-column widget: Small 1x1 -> Medium 2x1 -> Large 2x2 -> Small. */
  /**
   * Size button cycle over whole slots of the 2-row × 4-column Home grid, in stored half-row units:
   * one slot (1×2) → two wide (2×2) → two tall (1×4) → 2×2 slots (2×4) → one slot. Legacy
   * half-height sizes continue from the slot they display as.
   */
  fun nextWidgetSpan(current: Pair<Int, Int>): Pair<Int, Int> {
    val slot = HomePresentation.slotSpan(current.first, current.second)
    return when (slot.columns to slot.rows) {
      1 to 2 -> 2 to 2
      2 to 2 -> 1 to 4
      1 to 4 -> 2 to 4
      else -> 1 to 2
    }
  }

  fun load(context: Context): List<HomeWidget> {
    val raw =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
    return placementSnapshot.read(raw)
  }

  fun save(context: Context, widgets: List<HomeWidget>) = synchronized(RemoteCompanionStore.mutationLock) {
    context
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY, serialize(widgets))
        .apply()
  }

  /** Add is independent of the displayed layout; retain every currently saved widget. */
  fun add(context: Context, widget: HomeWidget): List<HomeWidget> =
      synchronized(RemoteCompanionStore.mutationLock) {
        withAdded(load(context), widget).also { save(context, it) }
      }

  /** Editing an old display must never replace a newer remote restore or native edit. */
  fun replaceIfUnchanged(
      context: Context,
      expected: List<HomeWidget>,
      widgets: List<HomeWidget>,
  ): Boolean = synchronized(RemoteCompanionStore.mutationLock) {
    if (load(context) != expected) return@synchronized false
    save(context, widgets)
    return true
  }

  fun observe(context: Context, changed: () -> Unit): () -> Unit =
      observeSettingsPreferenceChanges(
          context.getSharedPreferences(PREFS, Context.MODE_PRIVATE), setOf(KEY), changed)

  fun custom(kind: String, spanX: Int = DEFAULT_SPAN_X, spanY: Int = DEFAULT_SPAN_Y,
      explicitSize: Boolean = false): HomeWidget =
      HomeWidget(
          kind = kind,
          customId = "$kind:${UUID.randomUUID()}",
          spanX = normalizeSpan(spanX),
          spanY = normalizeSpan(spanY),
          explicitSize = explicitSize,
      )

  fun withAdded(widgets: List<HomeWidget>, widget: HomeWidget): List<HomeWidget> =
      (widgets.filterNot { it.key == widget.key } + widget).distinctBy { it.key }

  fun without(widgets: List<HomeWidget>, key: String): List<HomeWidget> =
      widgets.filterNot { it.key == key }

  fun normalizeSpan(span: Int): Int = span.coerceIn(1, MAX_SPAN)

  internal fun serialize(widgets: List<HomeWidget>): String {
    val arr = JSONArray()
    widgets.forEach { w ->
      val entry = JSONObject()
              .put("id", w.appWidgetId)
              .put("package", w.providerPackage)
              .put("class", w.providerClass)
              .put("spanX", normalizeSpan(w.spanX))
              .put("spanY", normalizeSpan(w.spanY))
              .put("kind", w.kind)
              .put("customId", w.customId)
      if (w.explicitSize) entry.put("explicitSize", true)
      w.slot?.takeIf { it.valid }?.let {
        entry.put("page", it.page).put("column", it.column).put("row", it.row)
      }
      arr.put(entry)
    }
    return arr.toString()
  }

  /** A saved slot only when all three fields are integers in range; anything else is unplaced. */
  private fun decodeSlot(obj: JSONObject): Slot? {
    fun int(name: String): Int? = (obj.opt(name) as? Number)?.toInt()
    val page = int("page") ?: return null
    val column = int("column") ?: return null
    val row = int("row") ?: return null
    return Slot(page, column, row).takeIf { it.valid }
  }

  internal fun deserialize(raw: String): List<HomeWidget> =
      runCatching {
            val arr = JSONArray(raw)
            buildList {
                  for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optInt("id", -1)
                    val pkg = obj.optString("package")
                    val cls = obj.optString("class")
                    val kind = obj.optString("kind", KIND_APP_WIDGET)
                    val customId = obj.optString("customId")
                    if (kind == KIND_APP_WIDGET && (id <= 0 || pkg.isBlank() || cls.isBlank())) {
                      continue
                    }
                    if (kind != KIND_APP_WIDGET && customId.isBlank()) continue
                    add(
                        HomeWidget(
                            appWidgetId = id,
                            providerPackage = pkg,
                            providerClass = cls,
                            spanX = normalizeSpan(obj.optInt("spanX", DEFAULT_SPAN_X)),
                            spanY = normalizeSpan(obj.optInt("spanY", DEFAULT_SPAN_Y)),
                            kind = kind,
                            customId = customId,
                            explicitSize = obj.optBoolean("explicitSize", false),
                            slot = decodeSlot(obj),
                        ))
                  }
                }
                .distinctBy { it.key }
          }
          .getOrDefault(emptyList())
}
