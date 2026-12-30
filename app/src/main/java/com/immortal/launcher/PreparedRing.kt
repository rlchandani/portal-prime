/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * The chosen ringtone and the drop-in chime, calculated on [worker] before anyone calls. Asking for either never waits:
 * what isn't ready is calculated then and there, with the same samples. Only one ringtone is kept (about 150 KB).
 *
 * [worker] must run its jobs one after another.
 */
internal class PreparedRing(
    private val worker: (() -> Unit) -> Unit,
    private val render: (CallRingtone) -> ShortArray = CallingRingtones::render,
    private val renderChime: () -> ShortArray = CallingRingtones::chime,
) {
  private class Ready(val tone: CallRingtone, val pcm: ShortArray)

  @Volatile private var ready: Ready? = null
  @Volatile private var readyChime: ShortArray? = null

  /** Call again when the setting may have changed. [chosen] is read on the worker, so the last job sees the last choice. */
  fun prepare(chosen: () -> CallRingtone) = worker {
    val tone = chosen()
    if (ready?.tone != tone) ready = Ready(tone, render(tone))
    if (readyChime == null) readyChime = renderChime()
  }

  /** One loop period of [tone]; for playing only, never to be changed. */
  fun ring(tone: CallRingtone): ShortArray = ready?.takeIf { it.tone == tone }?.pcm ?: render(tone)

  fun chime(): ShortArray = readyChime ?: renderChime()
}
