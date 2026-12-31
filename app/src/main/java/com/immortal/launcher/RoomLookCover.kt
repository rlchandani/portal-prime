/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Is anything drawn over the picture screen? The household's cards, notifications and alerts lie above every screen
 * without taking its focus. One that can't tell counts as showing. Main thread.
 */
internal class RoomLookCover(val cards: Map<String, () -> Boolean>) {
  fun showing(): Boolean = cards.values.any { card -> runCatching(card).getOrDefault(true) }

  companion object {
    val household = RoomLookCover(mapOf(
        "doorbell" to { DoorbellCardOverlay.showing },
        "dinner" to { DinnerCardOverlay.showing },
        "timer" to { TimerDoneOverlay.showing },
        "follow me" to { FollowMeCardOverlay.showing },
        "notification" to { NotificationOverlay.onScreen },
        "alert" to { ControlCenterBanners.onScreen }))
  }
}

/** For the lamp's timer: is a household card over the screen? Yes or no, nothing about which one or about a room. */
internal fun householdCardShowing(): Boolean = RoomLookCover.household.showing()
