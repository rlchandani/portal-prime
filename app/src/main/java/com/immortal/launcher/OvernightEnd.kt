/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Whether the end of a dark overnight window lights the panel again. The window put the screen off itself, so in
 * Always-on mode nothing else would bring the frame back until a touch. In Follow-presence mode the Portal's own
 * presence service lights the screen when someone comes in, so an empty room stays dark.
 */
internal object OvernightEnd {
  /**
   * What is true when the window-end alarm is delivered. Read then, never remembered from the window's start, so a
   * window that was turned off, moved or switched to the night clock meanwhile is judged as it is now.
   */
  data class Facts(
      val screensaverEnabled: Boolean,
      val overnightEnabled: Boolean,
      /** Still inside the window: it was moved, or the clock changed. */
      val inWindow: Boolean,
      val nightClock: Boolean,
      /** [DreamPolicy.holdScreenOn]: Always-on, and not a Portal Go saving its battery. */
      val frameHoldsScreen: Boolean,
      /** The screen is already on: someone is using it, or an alarm or wake light has it. */
      val screenInteractive: Boolean,
      /** A call, a routine, a video or an install confirmation. */
      val screenOwnedElsewhere: Boolean,
  )

  fun wakesPanel(f: Facts): Boolean =
      f.screensaverEnabled && f.overnightEnabled && !f.inWindow && !f.nightClock &&
          f.frameHoldsScreen && !f.screenInteractive && !f.screenOwnedElsewhere

  /**
   * The same for a window that was turned off, or moved so it is already over: no end alarm will come. [darkByWindow]
   * says the window put the panel off; a screen someone switched off stays off. The new switches themselves
   * (window off, night clock on) don't matter, only what darkened the panel.
   */
  fun wakesPanelAfterChange(f: Facts, darkByWindow: Boolean): Boolean =
      darkByWindow && wakesPanel(f.copy(overnightEnabled = true, nightClock = false))
}
