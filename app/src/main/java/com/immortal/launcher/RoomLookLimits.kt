/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * One instant on both clocks. [wallMs] can be set by anyone with the system settings; [elapsedMs] only runs forward
 * and starts again with the Portal, so it is trusted only inside one [boot] (Android's boot count, -1 when unknown).
 */
internal data class RoomLookMoment(val wallMs: Long, val elapsedMs: Long, val boot: Int) {
  fun sameBootAs(other: RoomLookMoment): Boolean = boot >= 0 && boot == other.boot
}

/**
 * How many pictures of this room Home Assistant may ask for. Every request that reaches the countdown counts, taken or
 * refused, so a script can't keep a countdown on the screen. Pure; [RoomLookRepository] keeps the list, so a restart
 * doesn't clear it.
 */
internal object RoomLookLimits {
  const val PER_MINUTE = 1
  const val PER_HOUR = 6
  const val PER_DAY = 20
  const val MINUTE_MS = 60_000L
  const val HOUR_MS = 60 * MINUTE_MS
  const val DAY_MS = 24 * HOUR_MS

  fun refusal(asked: List<RoomLookMoment>, now: RoomLookMoment): RoomLookRefusal? {
    val ages = asked.map { ageMs(it, now) }
    return when {
      ages.count { it < MINUTE_MS } >= PER_MINUTE -> RoomLookRefusal.ONE_A_MINUTE
      ages.count { it < HOUR_MS } >= PER_HOUR -> RoomLookRefusal.SIX_AN_HOUR
      ages.count { it < DAY_MS } >= PER_DAY -> RoomLookRefusal.TWENTY_A_DAY
      else -> null
    }
  }

  /** [asked] plus this request, without the ones no limit looks at any more. */
  fun record(asked: List<RoomLookMoment>, now: RoomLookMoment): List<RoomLookMoment> =
      asked.filter { ageMs(it, now) < DAY_MS } + now

  /**
   * How long ago [then] was. Within one boot the clock setting plays no part. Across a restart only the wall clock is
   * left; if that says "in the future" (it was set back, or lost with the power), the request is at least as old as
   * this boot. With no boot count either, it counts as just made: refusing is the safe mistake.
   */
  fun ageMs(then: RoomLookMoment, now: RoomLookMoment): Long {
    if (then.sameBootAs(now) && now.elapsedMs >= then.elapsedMs) return now.elapsedMs - then.elapsedMs
    val wall = now.wallMs - then.wallMs
    return when {
      wall >= 0 -> wall
      then.boot < 0 || now.boot < 0 || then.boot == now.boot -> 0L
      else -> now.elapsedMs.coerceAtLeast(0L)
    }
  }
}
