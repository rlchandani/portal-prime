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
  private var uncounted = 0
  /** What [NotificationOverlay] has room for: its title and two lines. */
  private const val MAX_LINES = 3
  /** Replaceable so tests can watch it. */
  internal var tell: (title: String, rest: String) -> Unit = { title, rest ->
    NotificationOverlay.show(NotifyPayload(title = title, message = rest, image = null, sound = null,
        position = NotifyPayload.Position.TOP, durationSec = (OverlayHold.SEEN_MS / 1_000L).toInt(), volume = 0f,
        wakeScreen = false, onTap = null), keep = true)
  }

  /** Before the accessibility service is there a message would be lost; [NotificationOverlay.attach] asks again. */
  internal var ready: () -> Boolean = { NotificationOverlay.ready }

  fun line(what: String, more: String): String = listOf(what, more).filter { it.isNotBlank() }.joinToString(" · ")

  fun add(what: String, more: String) { waiting += line(what, more) }

  /** [count] others came as well, and nobody kept what they were. */
  fun andMore(count: Int) { uncounted += count }

  fun show() {
    if (waiting.isEmpty() || !ready()) return
    val all = waiting.size + uncounted
    val lines = if (all <= MAX_LINES && uncounted == 0) waiting.toList()
        else waiting.take(MAX_LINES - 1).let { it + "and ${all - it.size} more" }
    waiting.clear()
    uncounted = 0
    tell(lines.first(), lines.drop(1).joinToString("\n"))
  }
}
