/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.HomeWidgetStore.HomeWidget

/**
 * What the simplified "Add a widget" picker offers (approved 2026-11-07): the everyday widgets
 * up front, everything else behind "More". Pure; nothing here touches storage.
 */
internal object HomeWidgetPicker {
  /** The everyday widgets: the approved seven in order, then Wi-Fi (the guest join QR). */
  val everyday: List<String> = listOf(
      HomeWidgetStore.KIND_WEATHER, HomeWidgetStore.KIND_CALENDAR, HomeWidgetStore.KIND_HA,
      HomeWidgetStore.KIND_TIMERS, HomeWidgetStore.KIND_TODO, HomeWidgetStore.KIND_ALARM,
      HomeWidgetStore.KIND_WORLD_CLOCK, HomeWidgetStore.KIND_WIFI, HomeWidgetStore.KIND_CALLS)

  /**
   * Built-in kinds behind "More" (the retire-candidates). Options needs Advanced settings; Photo
   * memory is offered only while Home has none (it is the page hero).
   */
  fun more(advanced: Boolean, photoMemoryAllowed: Boolean, sports: Boolean = false): List<String> = listOfNotNull(
      HomeWidgetStore.KIND_ROUTINES, HomeWidgetStore.KIND_CHORES, HomeWidgetStore.KIND_WORLD_CLOCK_DIGITAL,
      HomeWidgetStore.KIND_COUNTDOWN, HomeWidgetStore.KIND_QUESTION,
      HomeWidgetStore.KIND_TODAY, HomeWidgetStore.KIND_QUICK_CONTROLS, HomeWidgetStore.KIND_CRYPTO,
      HomeWidgetStore.KIND_NEWS, HomeWidgetStore.KIND_STOCKS,
      // Jarvis personalization: only while "learn from conversations" is on, so the picker is unchanged without it.
      HomeWidgetStore.KIND_SPORTS.takeIf { sports },
      HomeWidgetStore.KIND_OPTIONS.takeIf { advanced },
      HomeWidgetStore.KIND_PHOTO_MEMORY.takeIf { photoMemoryAllowed })

  fun photoMemoryAllowed(widgets: List<HomeWidget>): Boolean =
      widgets.none { it.kind == HomeWidgetStore.KIND_PHOTO_MEMORY }

  /**
   * Kinds whose real widget is cheap to show as a preview: local data only, no network or polling.
   * Every other kind gets a static representative preview so the picker never starts fetches.
   */
  val livePreviewKinds: Set<String> = setOf(
      HomeWidgetStore.KIND_TIMERS, HomeWidgetStore.KIND_TODO, HomeWidgetStore.KIND_ALARM,
      HomeWidgetStore.KIND_WORLD_CLOCK, HomeWidgetStore.KIND_WORLD_CLOCK_DIGITAL, HomeWidgetStore.KIND_QUICK_CONTROLS,
      HomeWidgetStore.KIND_COUNTDOWN, HomeWidgetStore.KIND_QUESTION)

  /**
   * Kinds whose real widget would fetch or poll, previewed instead by their own layout over what
   * Home already knows (HomeCachedWidgetPreview: the real widget's last reading, saved settings,
   * in-memory presence). They never start a request of their own.
   */
  val cachedPreviewKinds: Set<String> = setOf(
      HomeWidgetStore.KIND_WEATHER, HomeWidgetStore.KIND_CALENDAR, HomeWidgetStore.KIND_HA,
      HomeWidgetStore.KIND_CALLS)

  /** The More tile's list of what it holds: the extra kinds, then app widgets when there are any. */
  fun moreNames(more: List<String>, providerCount: Int): List<String> =
      more.map(::label) + listOfNotNull("Android app widgets".takeIf { providerCount > 0 })

  /** The shape a new widget of [kind] starts with: its natural size when it fits, else the first that does. */
  fun initialShape(kind: String, fitting: List<Pair<Int, Int>>): Pair<Int, Int>? {
    val natural = if (kind == HomeWidgetStore.KIND_PHOTO_MEMORY) 2 to 4 else 1 to 2
    return natural.takeIf { it in fitting } ?: fitting.firstOrNull()
  }

  fun label(kind: String): String = when (kind) {
    HomeWidgetStore.KIND_WEATHER -> "Weather"
    HomeWidgetStore.KIND_CALENDAR -> "Calendar"
    HomeWidgetStore.KIND_HA -> "Home Assistant"
    HomeWidgetStore.KIND_TIMERS -> "Timers"
    HomeWidgetStore.KIND_TODO -> "Household list"
    HomeWidgetStore.KIND_ALARM -> "Alarm"
    HomeWidgetStore.KIND_WORLD_CLOCK -> "World clock"
    HomeWidgetStore.KIND_WORLD_CLOCK_DIGITAL -> "Digital world clock"
    HomeWidgetStore.KIND_TODAY -> "Today"
    HomeWidgetStore.KIND_QUICK_CONTROLS -> "Quick controls"
    HomeWidgetStore.KIND_CRYPTO -> "Crypto"
    HomeWidgetStore.KIND_NEWS -> "News"
    HomeWidgetStore.KIND_STOCKS -> "Stocks"
    HomeWidgetStore.KIND_SPORTS -> "Sports"
    HomeWidgetStore.KIND_OPTIONS -> "Options"
    HomeWidgetStore.KIND_PHOTO_MEMORY -> "Photo memory"
    HomeWidgetStore.KIND_ROUTINES -> "Routines"
    HomeWidgetStore.KIND_CHORES -> "Chores"
    HomeWidgetStore.KIND_CALLS -> "Calls"
    HomeWidgetStore.KIND_WIFI -> "Wi-Fi"
    HomeWidgetStore.KIND_COUNTDOWN -> "Countdown"
    HomeWidgetStore.KIND_QUESTION -> "Question of the day"
    else -> "Widget"
  }

  /** A new widget's status, written on its picker tile; null for the established ones. */
  fun status(kind: String): FeatureStatus? = when (kind) {
    HomeWidgetStore.KIND_WORLD_CLOCK_DIGITAL -> FeatureRegistry.DIGITAL_WORLD_CLOCK
    HomeWidgetStore.KIND_COUNTDOWN -> FeatureRegistry.COUNTDOWN_CARD
    HomeWidgetStore.KIND_QUESTION -> FeatureRegistry.QUESTION_CARD
    else -> null
  }

  /** The line under a widget in the full library: whether Home has it, after its stage when it is new. */
  fun libraryNote(kind: String, onHome: Boolean): String =
      listOfNotNull(status(kind)?.stage?.label, if (onHome) "On your home" else "Add to your home").joinToString(" · ")

  fun icon(kind: String): String = when (kind) {
    HomeWidgetStore.KIND_WEATHER -> "weather"
    HomeWidgetStore.KIND_CALENDAR, HomeWidgetStore.KIND_TODAY -> "calendar"
    HomeWidgetStore.KIND_HA -> "ha_widget"
    HomeWidgetStore.KIND_TIMERS -> "timer"
    HomeWidgetStore.KIND_TODO -> "notes"
    HomeWidgetStore.KIND_ALARM -> "alarm"
    HomeWidgetStore.KIND_WORLD_CLOCK, HomeWidgetStore.KIND_WORLD_CLOCK_DIGITAL -> "clock"
    HomeWidgetStore.KIND_QUICK_CONTROLS -> "tools"
    HomeWidgetStore.KIND_NEWS -> "globe"
    HomeWidgetStore.KIND_PHOTO_MEMORY -> "photo"
    HomeWidgetStore.KIND_ROUTINES -> "timer"
    HomeWidgetStore.KIND_CHORES -> "tools"
    HomeWidgetStore.KIND_CALLS -> "calls"
    HomeWidgetStore.KIND_WIFI -> "wifi"
    HomeWidgetStore.KIND_COUNTDOWN -> "countdowns"
    HomeWidgetStore.KIND_QUESTION -> "bulb"
    HomeWidgetStore.KIND_SPORTS -> "interest_ball"
    HomeWidgetStore.KIND_CRYPTO, HomeWidgetStore.KIND_STOCKS, HomeWidgetStore.KIND_OPTIONS -> "calculator"
    else -> "apps"
  }
}
