/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.lang.reflect.Modifier

/**
 * [SleepScheduler] is one for the whole test process and remembers the night ("dark by the window", a call it waits for).
 * What one class left behind made another fail, depending on which ran first (found 2027-01-01).
 */
internal object SleepSchedulerMemory {
  /** Everything it can remember. Each starts as false, 0 or null; a new one has to be looked at before it is added here. */
  private val KNOWN = setOf("nightSessionActive", "nightSessionCtx", "lastUserWakeAt", "darkByWindow", "insideWindow",
      "sleepTimerRetries", "sleepTimerAfterCall", "sleepTimerTalked", "sleepTimerLastConnected", "callWait", "nightOwed",
      "idleWaitsForCall", "interrupted", "attendedSoFar", "inUseAtNight", "restWaits", "morningWaits", "idleWaits",
      "sleepTimerEndsAtMs")

  /** As in a process that has just started. */
  fun forget() {
    val fields = SleepScheduler::class.java.declaredFields
        .filter { Modifier.isStatic(it.modifiers) && !Modifier.isFinal(it.modifiers) && !it.isSynthetic }
    val names = fields.map { it.name }.toSet()
    check(names == KNOWN) { "SleepScheduler remembers something else now: new ${names - KNOWN}, gone ${KNOWN - names}" }
    for (field in fields) {
      field.isAccessible = true
      when (field.type) {
        java.lang.Boolean.TYPE -> field.setBoolean(null, false)
        java.lang.Integer.TYPE -> field.setInt(null, 0)
        java.lang.Long.TYPE -> field.setLong(null, 0L)
        else -> { check(!field.type.isPrimitive) { field.name }; field.set(null, null) }
      }
    }
  }
}
