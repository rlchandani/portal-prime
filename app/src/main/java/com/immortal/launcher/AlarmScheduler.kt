/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log

/** Arms the next alarm fire via AlarmManager; [AlarmReceiver] launches the ringing screen.
 *  Re-armed on boot and app start, and rescheduled after each fire. */
object AlarmScheduler {
  const val ACTION_FIRE = "com.immortal.launcher.ALARM_FIRE"
  internal const val ACTION_SNOOZE = "com.immortal.launcher.ALARM_SNOOZE"
  internal const val SNOOZE_RC = 0x5A1D
  private const val RC = 0x5A1C
  /** The other alarms ([MoreAlarms]) use `MORE_RC + id`, clear of [RC] and [SNOOZE_RC]. */
  private const val MORE_RC = 0x5A30
  internal val moreLock = Any()

  private fun alarms(c: Context) = c.getSystemService(AlarmManager::class.java)

  private fun pi(c: Context, dueMs: Long, create: Boolean, id: Int = MoreAlarms.MAIN_ID): PendingIntent? {
    val flags = (if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE) or
        PendingIntent.FLAG_IMMUTABLE
    val intent = Intent(c, AlarmReceiver::class.java).setAction(ACTION_FIRE).putExtra(AlarmLateness.EXTRA_DUE, dueMs)
    if (id != MoreAlarms.MAIN_ID) intent.putExtra(AlarmRinging.EXTRA_ID, id)
    return PendingIntent.getBroadcast(c, requestCode(id), intent, flags)
  }

  internal fun requestCode(id: Int): Int = if (id == MoreAlarms.MAIN_ID) RC else MORE_RC + id

  /** Each alarm's snooze has its own slot, so snoozing one never drops another's. Main = [SNOOZE_RC]. */
  internal fun snoozeRequestCode(id: Int): Int = SNOOZE_RC + id.coerceIn(0, MoreAlarms.MAX)

  /** Re-arm regular occurrences. Every pending snooze stays unless [cancelSnooze] ends the main alarm's. */
  fun reschedule(context: Context, cancelSnooze: Boolean = false) {
    if (cancelSnooze) cancelSnooze(context, MoreAlarms.MAIN_ID)
    armMain(context)
    rescheduleMore(context)
  }

  /** Read and armed under the lock its writes take, so an overlapping call can't arm an old time last. */
  private fun armMain(context: Context, lateSpec: String? = null): Unit = synchronized(AlarmConfig.lock) {
    arm(context, MoreAlarms.MAIN_ID, AlarmConfig.load(context), lateSpec)
  }

  /** Re-arms only the other alarms (each in its own slot); the main alarm and any snooze are left alone. */
  fun rescheduleMore(context: Context) = rescheduleMore(context, emptyMap())

  /** Read and armed under one lock: an overlapping call with an older list can't arm an old time last. */
  private fun rescheduleMore(context: Context, late: Map<Int, String>): Unit = synchronized(moreLock) {
    val more = runCatching { MoreAlarms.loadSettled(context) }.getOrDefault(emptyList())
    for (id in 1..MoreAlarms.MAX) arm(context, id, more.firstOrNull { it.id == id }?.config, late[id])
  }

  /**
   * Skips the ring at [atMs] of the repeating [alarm], both as the household saw them, and arms the following one now.
   * A pending snooze stays. If the disk refuses, nothing has changed and [AlarmNotSavedException] is thrown.
   */
  internal fun skipNext(context: Context, alarm: MoreAlarms.Alarm, atMs: Long): AlarmSkip.Outcome = locked(alarm.id) {
    val saved = savedConfig(context, alarm.id)
    val now = AlarmLedgerStore.now(context)
    val refusal = AlarmSkip.refusal(saved, alarm.config, atMs, now)
    if (refusal != null) AlarmSkip.Outcome.Refused(refusal) else {
      val skip = AlarmSkip.of(alarm.id, alarm.config, atMs, now)
      AlarmSkipStore.save(context, skip)
      // Until this is written a restart still rings: [settledSkip] believes the ledger.
      AlarmLedgerStore.edit(context) { it.withoutComing(alarm.id, now) }
      arm(context, alarm.id, saved)
      AlarmSkip.Outcome.Skipped(atMs, AlarmSkip.nextRing(alarm.config, skip, now))
    }
  }

  /** [id]'s skipped ring rings after all. Armed even if the disk refuses; then [AlarmNotSavedException] says so. */
  fun undoSkip(context: Context, id: Int): Unit = locked(id) {
    val removed = runCatching { AlarmSkipStore.remove(context, id) }
    AlarmLedgerStore.edit(context) { it.withoutComing(id, AlarmLedgerStore.now(context)) }
    arm(context, id, savedConfig(context, id))
    removed.getOrThrow()
  }

  /** [id] was saved again, perhaps with the same time: whoever did that expects it to ring. Call before re-arming it. */
  fun forgetSkip(context: Context, id: Int) {
    locked(id) { if (id in AlarmSkipStore.load(context)) AlarmSkipStore.settle(context, id, null) else Unit }
  }

  /** For every alarm, the main one first: the ring it skips, if any, and the next one that will be heard. */
  internal fun upcoming(context: Context): List<AlarmSkip.Upcoming> {
    val skips = AlarmSkipStore.load(context)
    val now = AlarmLedgerStore.now(context)
    return MoreAlarms.all(context).map { AlarmSkip.upcoming(it, skips[it.id], now) }
  }

  /** Under the lock [id] is armed with, so a skip and a re-arm never overlap. */
  private fun <T> locked(id: Int, block: () -> T): T =
      synchronized(if (id == MoreAlarms.MAIN_ID) AlarmConfig.lock else moreLock) { block() }

  private fun savedConfig(context: Context, id: Int): AlarmConfig.Config? =
      if (id == MoreAlarms.MAIN_ID) AlarmConfig.load(context)
      else MoreAlarms.loadSettled(context).firstOrNull { it.id == id }?.config

  /**
   * [id]'s skip if it still counts; one that doesn't is deleted here. When the ledger says the skipped ring itself was
   * armed, the skip was never finished or its undo didn't reach the disk: it doesn't count.
   */
  private fun settledSkip(context: Context, id: Int, cfg: AlarmConfig.Config?, now: AlarmLedger.Moment): AlarmSkip? {
    val stored = AlarmSkipStore.load(context)[id] ?: return null
    val armedAnyway = AlarmLedgerStore.load(context).armed[id]?.let { it.atMs == stored.atMs && it.spec == stored.spec } == true
    val kept = if (cfg != null && !armedAnyway && stored.isNext(cfg, now)) stored.anchored(now) else null
    if (kept != stored) AlarmSkipStore.settle(context, id, kept)
    return kept
  }

  /** Ends [id]'s snooze: it was turned off, or removed. */
  fun cancelSnooze(context: Context, id: Int) {
    snoozePi(context, id, "", create = false)?.let { alarms(context).cancel(it); it.cancel() }
    AlarmLedgerStore.edit(context) { it.withoutSnooze(id) }
  }

  /** [id] rings now: a second copy armed by [recover] in a process this very snooze started must not follow it. */
  internal fun snoozeDelivered(context: Context, id: Int) {
    snoozePi(context, id, "", create = false)?.let { alarms(context).cancel(it); it.cancel() }
  }

  /** Rings [id] again in [minutes]. Saved, so a reboot can bring it back ([recover]). */
  fun snooze(context: Context, id: Int, label: String, minutes: Int) {
    val kept = minutes.coerceIn(AlarmSnooze.ALLOWED_MINUTES)
    AlarmLedgerStore.edit(context) { it.snoozed(id, label, kept, AlarmLedgerStore.now(context)) }
    armSnooze(context, id, label, kept * 60_000L)
  }

  /**
   * App start, boot or a clock change: brings back pending snoozes, rings what was jumped over a moment ago, reports
   * what was missed while the Portal was off, and arms every alarm's next time.
   */
  fun recover(context: Context) {
    val sunrise = SunriseConfig.load(context)
    val on = MoreAlarms.all(context).filter { it.config.enabled }.associate { it.id to AlarmLedger.spec(it.config) } +
        if (sunrise.enabled) mapOf(WakeLightState.LEDGER_ID to AlarmLedger.spec(sunrise)) else emptyMap()
    val now = AlarmLedgerStore.now(context)
    var recovery = AlarmLedger.Recovery(AlarmLedger(), emptyMap(), emptySet())
    val before = AlarmLedgerStore.load(context)
    AlarmLedgerStore.edit(context) { ledger -> ledger.recovered(now, on, ringLive = AlarmRinging.current() != null).also { recovery = it }.ledger }
    recovery.snoozeDelays.forEach { (id, delay) ->
      armSnooze(context, id, recovery.ledger.snoozes[id]?.label ?: "Alarm", delay)
    }
    // With the time and days that were late: one saved again since then gets its new time instead.
    val late = on.filterKeys { it in recovery.late }
    armMain(context, late[MoreAlarms.MAIN_ID])
    rescheduleMore(context, late)
    SunriseScheduler.arm(context, late = WakeLightState.LEDGER_ID in recovery.late)
    if (recovery.ledger.missed.any { it !in before.missed }) MissedAlarms.notify(context, recovery.ledger)
  }

  private fun snoozePi(context: Context, id: Int, label: String, create: Boolean): PendingIntent? =
      PendingIntent.getBroadcast(context, snoozeRequestCode(id),
          Intent(context, AlarmReceiver::class.java).setAction(ACTION_SNOOZE)
              .putExtra(AlarmRinging.EXTRA_ID, id).putExtra(AlarmRingActivity.EXTRA_LABEL, label),
          (if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE) or PendingIntent.FLAG_IMMUTABLE)

  private fun armSnooze(context: Context, id: Int, label: String, delayMs: Long) {
    val p = snoozePi(context, id, label, create = true) ?: return
    val am = alarms(context)
    AlarmSnooze.scheduleIn(
        exact = { type, at -> am.setExactAndAllowWhileIdle(type, at, p) },
        fallback = { type, at -> am.setAndAllowWhileIdle(type, at, p) },
        delayMs = delayMs)
  }

  /** Arms [id]'s next time that isn't skipped, or at once when it is still the alarm that was late ([lateSpec]); a null or disabled [cfg] only cancels it. */
  private fun arm(context: Context, id: Int, cfg: AlarmConfig.Config?, lateSpec: String? = null) {
    pi(context, 0L, create = false, id = id)?.let { alarms(context).cancel(it); it.cancel() }
    val now = AlarmLedgerStore.now(context)
    val late = cfg != null && lateSpec == AlarmLedger.spec(cfg)
    val skip = settledSkip(context, id, cfg, now)
    val at = cfg?.let { AlarmSkip.nextRing(it, skip, now) }
        ?.let { if (late) now.wallMs else it }
    AlarmLedgerStore.edit(context) {
      it.armedFor(id, cfg?.label.orEmpty(), cfg?.let(AlarmLedger::spec).orEmpty(), at, now)
    }
    if (at == null) return
    val p = pi(context, at, create = true, id = id) ?: return
    WakeAlarmClock.set(context, at, p, AlarmSettingsActivity::class.java)
  }
}

/** The system's alarm-clock alarm: on time even on an unplugged Portal in deep sleep, unlike the "while idle" kinds. */
internal object WakeAlarmClock {
  fun set(context: Context, atMs: Long, fire: PendingIntent, settings: Class<*>) {
    val am = context.getSystemService(AlarmManager::class.java)
    runCatching {
      val show = PendingIntent.getActivity(context, 0, Intent(context, settings), PendingIntent.FLAG_IMMUTABLE)
      am.setAlarmClock(AlarmManager.AlarmClockInfo(atMs, show), fire)
    }.recoverCatching {
      Log.w(TAG, "alarm clock refused; using an exact alarm", it)
      am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, fire)
    }.recoverCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, fire) }
        .onFailure { Log.w(TAG, "alarm not armed", it) }
  }

  private const val TAG = "ImmortalAlarm"
}
