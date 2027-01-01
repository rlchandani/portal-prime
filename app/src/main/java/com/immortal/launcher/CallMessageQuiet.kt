/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Other apps' music waits while a video message is watched or recorded: over a message it is hard to understand, and in
 * a recording it stays for good. Held exactly while the page is on the screen; [LowerOthers.pausing] has no limit of its
 * own. Main thread.
 */
internal class CallMessageQuiet(private val pauseOthers: () -> LowerOthers.Hold) {
  private var others: LowerOthers.Hold? = null

  fun pageStarted() { if (others == null) others = pauseOthers() }

  fun pageStopped() {
    others?.release()
    others = null
  }
}
