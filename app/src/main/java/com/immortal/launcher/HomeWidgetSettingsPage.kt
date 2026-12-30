/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

/**
 * The Settings page Customize › Settings opens for a built-in widget kind. Kinds without a page of
 * their own open the closest one: Routines and Chores are edited in Portal Toolkit (Phone Remote pairs
 * it), Wi-Fi shows the Guest card's network, and Sports follows Jarvis › Learn from conversations.
 */
internal object HomeWidgetSettingsPage {
  data class Target(val page: String, val control: String? = null)

  fun of(kind: String): Target = when (kind) {
    HomeWidgetStore.KIND_WORLD_CLOCK, HomeWidgetStore.KIND_WORLD_CLOCK_DIGITAL -> Target("world")
    HomeWidgetStore.KIND_TODAY -> Target("calendar")
    HomeWidgetStore.KIND_PHOTO_MEMORY -> Target("sources")
    HomeWidgetStore.KIND_QUICK_CONTROLS -> Target("quickbar")
    HomeWidgetStore.KIND_ROUTINES, HomeWidgetStore.KIND_CHORES -> Target(SettingsPageIds.PHONE)
    HomeWidgetStore.KIND_WIFI -> Target(SettingsPageIds.GUEST)
    HomeWidgetStore.KIND_SPORTS -> Target(SettingsPageIds.JARVIS, "jarvis.learnFromConversations")
    HomeWidgetStore.KIND_COUNTDOWN -> Target("countdowns")
    // Nothing to set: the list of widget pages.
    HomeWidgetStore.KIND_QUESTION -> Target("widgets")
    else -> Target(kind)
  }
}
