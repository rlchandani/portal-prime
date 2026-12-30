/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * The shared reminders this Portal lately sent to phones, by id and seq: a phone's edit names the seq it started from,
 * and comparing with that version tells what the person changed. In memory only; the phone's protocol stays as it is.
 * Any thread.
 */
internal class ReminderServed(private val max: Int = MAX) {
  /** Null: two different versions had this seq (edited on two Portals at once), so it can't be told which one was seen. */
  private val versions = LinkedHashMap<Pair<String, Long>, Reminder?>()

  @Synchronized fun remember(sent: List<Reminder>) {
    for (r in sent) {
      val key = r.id to r.seq
      val told = if (key !in versions || versions[key] == r) r else null
      versions.remove(key) // to the end: the oldest go first
      versions[key] = told
    }
    while (versions.size > max) versions.remove(versions.keys.first())
  }

  @Synchronized fun version(id: String, seq: Long): Reminder? = versions[id to seq]

  private companion object {
    /** A few versions of a full list. */
    const val MAX = 4 * ReminderLimits.MAX_LIVE
  }
}
