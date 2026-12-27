/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.Instant
import java.time.ZoneId

/** "For 1 hour / 4 hours / Until quiet hours (12 hours at most)". Quiet hours end the first two early as well. */
internal enum class RoomLookTime(val maxMs: Long) {
  ONE_HOUR(RoomLookLimits.HOUR_MS),
  FOUR_HOURS(4 * RoomLookLimits.HOUR_MS),
  UNTIL_QUIET(12 * RoomLookLimits.HOUR_MS),
}

/** The quiet-hours setting as read. A null one was unreadable and counts as quiet. */
internal data class RoomLookQuiet(val on: Boolean, val startMin: Int, val endMin: Int)

/** A permission someone at the Portal gave at [at]. Lives in memory only ([RoomLookGate]), so a restart ends it. */
internal data class RoomLookGrant(val at: RoomLookMoment, val endWallMs: Long, val endElapsedMs: Long)

/** When a permission starts and ends. Pure. */
internal object RoomLookWindow {
  private const val MINUTES_PER_HOUR = 60

  /** The permission for [time] from [now], ending no later than the next quiet hours. */
  fun grant(time: RoomLookTime, now: RoomLookMoment, quiet: RoomLookQuiet, zone: ZoneId): RoomLookGrant {
    val untilQuiet = nextQuietStart(now.wallMs, quiet, zone)?.let { it - now.wallMs } ?: Long.MAX_VALUE
    val length = minOf(time.maxMs, untilQuiet)
    return RoomLookGrant(now, now.wallMs + length, now.elapsedMs + length)
  }

  /**
   * Why [grant] is over at [now], or null while it holds. Both clocks count: setting the clock back never adds time,
   * setting it forward only ends the permission sooner. Quiet hours that began and ended since the grant end it too,
   * also when they were moved in Settings meanwhile.
   */
  fun over(grant: RoomLookGrant, now: RoomLookMoment, quiet: RoomLookQuiet?, zone: ZoneId): RoomLookRefusal? {
    if (!grant.at.sameBootAs(now) || now.elapsedMs < grant.at.elapsedMs) return RoomLookRefusal.RESTARTED
    if (quiet == null || quietAt(now.wallMs, quiet, zone)) return RoomLookRefusal.QUIET_HOURS
    if (now.elapsedMs >= grant.endElapsedMs || now.wallMs >= grant.endWallMs) return RoomLookRefusal.TIME_UP
    val began = nextQuietStart(grant.at.wallMs, quiet, zone)
    return if (began != null && began <= now.wallMs) RoomLookRefusal.QUIET_HOURS else null
  }

  /** The end as a clock time, sooner than granted when quiet hours were moved forward since. */
  fun endsAt(grant: RoomLookGrant, quiet: RoomLookQuiet, zone: ZoneId): Long =
      minOf(grant.endWallMs, nextQuietStart(grant.at.wallMs, quiet, zone) ?: Long.MAX_VALUE)

  fun quietAt(wallMs: Long, quiet: RoomLookQuiet, zone: ZoneId): Boolean {
    val t = Instant.ofEpochMilli(wallMs).atZone(zone)
    return quiet.on && ChimeConfig.inQuietWindow(t.hour * MINUTES_PER_HOUR + t.minute, quiet.startMin, quiet.endMin)
  }

  /** The first start of quiet hours after [fromMs], or null when there are none. */
  fun nextQuietStart(fromMs: Long, quiet: RoomLookQuiet, zone: ZoneId): Long? {
    if (!quiet.on || quiet.startMin == quiet.endMin) return null
    val day = Instant.ofEpochMilli(fromMs).atZone(zone).toLocalDate()
    return (0L..1L).map { ahead ->
      day.plusDays(ahead).atTime(quiet.startMin / MINUTES_PER_HOUR, quiet.startMin % MINUTES_PER_HOUR)
          .atZone(zone).toInstant().toEpochMilli()
    }.firstOrNull { it > fromMs }
  }
}
