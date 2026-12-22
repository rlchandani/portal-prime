/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.lang.ref.WeakReference

/**
 * A system dream draws over Hearthpane without stopping it: the Activity underneath stays resumed (see
 * [rememberWallClockMinute]). So when [PhotoDreamService] drew its own frame over a photo frame already on screen
 * (presence mode, or a handover that timed out), both decoded and animated at once. The dream reports its frame
 * here, and a frame underneath stops working until the dream is gone. Main thread only.
 */
internal object DreamFrameCover {
  private var dream = WeakReference<Any>(null)
  private val hosts = LinkedHashSet<() -> Unit>()

  val covering: Boolean get() = dream.get() != null

  /** [owner]'s dream window now shows a photo frame of its own. */
  fun shown(owner: Any) {
    dream = WeakReference(owner)
    notifyHosts()
  }

  /** [owner]'s window is gone. A late call from an older dream changes nothing. */
  fun gone(owner: Any) {
    if (dream.get() !== owner) return
    dream.clear()
    notifyHosts()
  }

  /** [onChange] runs whenever a dream frame starts or stops covering this host. */
  fun observe(onChange: () -> Unit) { hosts += onChange }

  fun stopObserving(onChange: () -> Unit) { hosts -= onChange }

  /**
   * Whether a frame hosted in Hearthpane's own window should be decoding and animating. One still loading its first
   * photo ([photoShown] false) carries on under the dream, so there is a photo to show when the dream goes.
   */
  fun hostActive(started: Boolean, interactive: Boolean, photoShown: Boolean): Boolean =
      started && interactive && !(covering && photoShown)

  private fun notifyHosts() = hosts.toList().forEach { it() }
}
