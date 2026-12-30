/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.Calendar

/**
 * What the alarms need to remember outside AlarmManager, which forgets everything at a reboot and can't be asked
 * anything: when each alarm is due, each pending snooze, the ring under way, and the alarms that were missed.
 * Immutable; every rule here is pure ([Moment] in, new ledger out). [AlarmLedgerStore] saves it.
 */
internal data class AlarmLedger(
    val armed: Map<Int, Armed> = emptyMap(),
    val snoozes: Map<Int, Snooze> = emptyMap(),
    val ringing: Ringing? = null,
    val missed: List<Missed> = emptyList(),
    /** Alarms (and the light) turned off while their settings couldn't be saved: off, whatever those say. */
    val keptOff: Set<Int> = emptySet(),
    /** The sunrise light while it waits for a call to end; gone once it opened, was missed or isn't wanted any more. */
    val lightWaiting: Missed? = null,
) {
  /** One reading of both clocks. [boot] counts the device's boots; [elapsedMs] restarts at each. */
  data class Moment(val wallMs: Long, val elapsedMs: Long, val boot: Int)

  /**
   * An alarm handed to AlarmManager. [spec] is its time and days, so an edited alarm is never called missed. [doubted]:
   * its settings were damaged after a change this may not know, so it rings once but is never saved again from here.
   */
  data class Armed(val id: Int, val label: String, val atMs: Long, val spec: String, val setAtMs: Long,
      val doubted: Boolean = false)

  /** [clockUnsure]: the clock was not set yet after a boot, so [atMs] still has to be compared once it is. */
  data class Snooze(val id: Int, val label: String, val minutes: Int, val atMs: Long, val elapsedAtMs: Long,
      val elapsedSetMs: Long, val boot: Int, val clockUnsure: Boolean = false)

  /** [earlier]: alarms this one cut in on before anybody answered; they are missed only if this one is too. */
  data class Ringing(val id: Int, val label: String, val sinceMs: Long, val earlier: List<Missed> = emptyList())

  data class Missed(val id: Int, val label: String, val atMs: Long)

  /** What [recovered] asks AlarmManager for. [late] alarms and snoozes with no time left ring at once. */
  data class Recovery(val ledger: AlarmLedger, val snoozeDelays: Map<Int, Long>, val late: Set<Int>)

  fun ringStarted(id: Int, label: String, now: Moment) = copy(
      // A ring resumed after a crash keeps its first start, so a ring that crashes the app can't come back for ever.
      ringing = Ringing(id, label, snoozes[id]?.takeIf { it.minutes == 0 }?.atMs ?: now.wallMs,
          earlier = ringing?.takeIf { it.id != id }?.let { it.earlier + Missed(it.id, it.label, it.sinceMs) }
              ?: ringing?.earlier.orEmpty()),
      snoozes = snoozes - id,
      // A snooze that rings doesn't use up the alarm's own next time, which nothing arms again after it.
      armed = if (id in snoozes && (armed[id]?.atMs ?: 0L) > now.wallMs) armed else armed - id,
      // It rang after all (a delivery that reached a starting process a moment after the check).
      missed = missed.filterNot { it.id == id && now.wallMs - it.atMs in 0..LATE_MS })

  fun ringAnswered() = copy(ringing = null)

  /** Somebody stopped the alarm: they are up, so a light that still waits isn't wanted. */
  fun ringStopped() = copy(ringing = null, lightWaiting = null)

  fun lightWaits(light: Missed) = (lightWaiting?.let(::withMissed) ?: this).copy(lightWaiting = light)

  /** [light] waits no longer; a later one still does. */
  fun lightDone(light: Missed, missed: Boolean = false): AlarmLedger = when {
    lightWaiting != light -> this
    missed -> copy(lightWaiting = null).withMissed(light)
    else -> copy(lightWaiting = null)
  }

  /** Nobody answered: the ring is over, and the household is told. */
  fun ringUnanswered(id: Int, label: String, now: Moment): AlarmLedger =
      (ringing?.earlier.orEmpty() + Missed(id, label, ringing?.takeIf { it.id == id }?.sinceMs ?: now.wallMs))
          .fold(copy(ringing = null)) { l, missed -> l.withMissed(missed) }

  /** [id] was delivered, whatever came of it: it can't be missed any more. */
  fun delivered(id: Int) = copy(armed = armed - id)

  /** Turned off by the household, which only this can remember: [keptOff]. */
  fun turnedOff(id: Int) = copy(armed = armed - id, snoozes = snoozes - id, keptOff = keptOff + id)

  /** From here on its own settings count again. */
  fun turnedOn(id: Int) = copy(keptOff = keptOff - id)

  /** [id]'s coming ring was skipped or given back, so it is not the one to miss. One already due stays for [recovered]. */
  fun withoutComing(id: Int, now: Moment): AlarmLedger =
      if ((armed[id]?.atMs ?: now.wallMs) > now.wallMs) copy(armed = armed - id) else this

  fun snoozed(id: Int, label: String, minutes: Int, now: Moment): AlarmLedger {
    val ms = minutes * MINUTE_MS
    return copy(ringing = null, snoozes = snoozes + (id to
        Snooze(id, label, minutes, now.wallMs + ms, now.elapsedMs + ms, now.elapsedMs, now.boot)))
  }

  fun withoutSnooze(id: Int) = copy(snoozes = snoozes - id)

  fun withMissed(entry: Missed) = copy(missed = (missed.filterNot { it == entry } + entry).takeLast(MAX_MISSED))

  fun missedSeen() = copy(missed = emptyList())

  fun recentMissed(nowMs: Long): List<Missed> = missed.filter { nowMs - it.atMs < MISSED_SHOWN_MS }.sortedByDescending { it.atMs }

  /** Records that [id] is armed for [atMs], or (null) no longer armed. */
  fun armedFor(id: Int, label: String, spec: String, atMs: Long?, now: Moment): AlarmLedger {
    if (atMs == null) return if (id in armed) copy(armed = armed - id) else this
    val old = armed[id]
    // A clock far behind the last arming is one the Portal hasn't set yet after a power cut. Keep the real time, or
    // the alarm that was due while it was off could never be called missed.
    if (old != null && old.spec == spec && now.wallMs < old.setAtMs - CLOCK_BEHIND_MS) return this
    // Due already and not delivered: [recovered] decides whether it still rings; re-arming must not hide it.
    if (old != null && old.spec == spec && old.atMs <= now.wallMs) return this
    // Unchanged: nothing to save (every edit re-arms all six slots).
    if (old != null && old.atMs == atMs && old.spec == spec && old.label == label && !old.doubted) return this
    return copy(armed = armed + (id to Armed(id, label, atMs, spec, now.wallMs)))
  }

  /** Until they are armed again from settings that can be read, alarms [ids] aren't sure ([Armed.doubted]). */
  fun doubted(ids: IntRange): AlarmLedger =
      copy(armed = armed.mapValues { (id, a) -> if (id in ids) a.copy(doubted = true) else a })

  /** Alarms [ids] can't be read any more: those due more than [LATE_MS] ago were missed. A later one stays as it is. */
  fun missedUnread(ids: Set<Int>, now: Moment): AlarmLedger =
      armed.values.filter { it.id in ids && now.wallMs - it.atMs > LATE_MS }.sortedBy { it.atMs }
          .fold(this) { l, a -> l.copy(armed = l.armed - a.id).withMissed(Missed(a.id, a.label, a.atMs)) }

  /**
   * After an app start, a boot or a clock change: which snoozes to arm again and for how long, and which alarms were
   * missed. An alarm that came due while the Portal was off, or that a clock change jumped over, still rings if that
   * was at most [LATE_MS] ago; an older one is reported, not rung. [specs] are the alarms that are on;
   * [ringLive]: this process is ringing right now (the clock was set mid-ring), so the ring needs no rescue.
   */
  fun recovered(now: Moment, specs: Map<Int, String>, ringLive: Boolean = false): Recovery {
    var next = this
    val delays = mutableMapOf<Int, Long>()
    snoozes.values.sortedBy { it.id }.forEach { s ->
      val left = s.leftMs(now)
      if (left < -LATE_MS) {
        next = next.withoutSnooze(s.id).withMissed(Missed(s.id, s.label, s.atMs))
      } else {
        val length = s.minutes * MINUTE_MS
        val delay = left.coerceIn(0L, length)
        val unsure = (s.clockUnsure || !s.sameBoot(now)) && s.atMs - now.wallMs > length
        delays[s.id] = delay
        next = next.copy(snoozes = next.snoozes + (s.id to s.copy(
            atMs = if (unsure) s.atMs else now.wallMs + delay, elapsedAtMs = now.elapsedMs + delay,
            elapsedSetMs = now.elapsedMs, boot = now.boot, clockUnsure = unsure)))
      }
    }
    // The app or the Portal went down mid-ring: carry on while the ring would still be under way.
    ringing?.takeUnless { ringLive }?.let { ring ->
      next = next.ringAnswered()
      if (now.wallMs - ring.sinceMs in 0..AlarmRinging.RING_MS) {
        delays[ring.id] = 0L
        next = next.copy(snoozes = next.snoozes + (ring.id to Snooze(ring.id, ring.label, 0, ring.sinceMs,
            now.elapsedMs, now.elapsedMs, now.boot)))
      } else next = (ring.earlier + Missed(ring.id, ring.label, ring.sinceMs)).fold(next) { l, missed -> l.withMissed(missed) }
    }
    val late = mutableSetOf<Int>()
    armed.values.filter { specs[it.id] == it.spec && it.atMs <= now.wallMs }.sortedBy { it.atMs }.forEach { a ->
      if (now.wallMs - a.atMs <= LATE_MS) late += a.id
      else next = next.withMissed(Missed(a.id, a.label, a.atMs))
      next = next.copy(armed = next.armed - a.id)
    }
    return Recovery(next, delays, late)
  }

  private fun Snooze.sameBoot(now: Moment) = boot == now.boot && now.elapsedMs >= elapsedSetMs

  private fun Snooze.leftMs(now: Moment): Long {
    val byWall = atMs - now.wallMs
    // Within one boot the steady clock decides, so setting the time or the zone never moves a snooze.
    return if (sameBoot(now) && (!clockUnsure || byWall > minutes * MINUTE_MS)) elapsedAtMs - now.elapsedMs else byWall
  }

  companion object {
    /** A snooze or alarm this recently past still rings; older than this it is reported as missed. */
    const val LATE_MS = 10 * 60_000L
    /** Missed alarms stay on screen this long unless dismissed. */
    const val MISSED_SHOWN_MS = 24 * 60 * 60_000L
    const val MAX_MISSED = 5
    /** More than this before a time already seen, the clock has not been set since a power cut. */
    const val CLOCK_BEHIND_MS = 60 * 60_000L
    private const val MINUTE_MS = 60_000L

    fun spec(c: AlarmConfig.Config): String = spec(c.hour, c.minute, c.days)
    fun spec(c: SunriseConfig.Config): String = spec(c.hour, c.minute, c.days)

    /** The alarm [armed] was armed for, turned on. Null when it is doubted or its spec isn't exactly what [spec] writes. */
    fun config(armed: Armed): AlarmConfig.Config? {
      if (armed.doubted) return null
      val parts = armed.spec.split(":")
      if (parts.size != 3) return null
      val hour = parts[0].toIntOrNull()?.takeIf { it in 0..23 } ?: return null
      val minute = parts[1].toIntOrNull()?.takeIf { it in 0..59 } ?: return null
      val days = if (parts[2].isEmpty()) emptySet<Int>() else parts[2].split(",")
          .map { day -> day.toIntOrNull()?.takeIf { it in Calendar.SUNDAY..Calendar.SATURDAY } ?: return null }.toSet()
      return AlarmConfig.Config(true, hour, minute, armed.label, days).takeIf { spec(it) == armed.spec }
    }

    private fun spec(hour: Int, minute: Int, days: Set<Int>) = "$hour:$minute:" + days.sorted().joinToString(",")
  }
}
