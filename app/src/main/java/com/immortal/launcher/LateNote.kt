/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * What came during a call that kept every card away and is no news any more: told once afterwards, all of it in one
 * message, each with its time. Main thread.
 */
internal object LateNote {
  private val waiting = mutableListOf<String>()
  /** Replaceable so tests can watch it. */
  internal var tell: (title: String, rest: String) -> Unit = { title, rest ->
    NotificationOverlay.show(NotifyPayload(title = title, message = rest, image = null, sound = null,
        position = NotifyPayload.Position.TOP, durationSec = (OverlayHold.SEEN_MS / 1_000L).toInt(), volume = 0f,
        wakeScreen = false, onTap = null))
  }

  /** Before the accessibility service is there a message would be lost; [NotificationOverlay.attach] asks again. */
  internal var ready: () -> Boolean = { NotificationOverlay.ready }

  fun line(what: String, more: String): String = listOf(what, more).filter { it.isNotBlank() }.joinToString(" · ")

  fun add(what: String, more: String) { waiting += line(what, more) }

  fun show() {
    if (waiting.isEmpty() || !ready()) return
    val lines = waiting.toList()
    waiting.clear()
    tell(lines.first(), lines.drop(1).joinToString("\n"))
  }
}
