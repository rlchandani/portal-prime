/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Whether an app's icon fills its own tile ([IconRenderer.hasOwnBackground], a scan of every pixel), kept per package
 * and version. Tiles used to scan on the main thread each time one entered the grid. One entry per [slot] (package
 * and activity), replaced when its version changes. Any thread.
 */
internal class IconFillCache {
  private data class Entry(val version: Long, val filled: Boolean)
  private val entries = java.util.concurrent.ConcurrentHashMap<String, Entry>()

  /** [version] null (unreadable): measured every time, never kept. */
  fun filled(slot: String, version: Long?, measure: () -> Boolean): Boolean {
    if (version == null) return measure()
    entries[slot]?.takeIf { it.version == version }?.let { return it.filled }
    return measure().also { entries[slot] = Entry(version, it) }
  }

  companion object { val shared = IconFillCache() }
}
