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
  private const val TAG = "ImmortalAlarm"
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
  private fun armMain(context: Context, lateSpec: String? = null,
      clock: () -> AlarmLedger.Moment = { AlarmLedgerStore.now(context) }): Unit = synchronized(AlarmConfig.lock) {
    val cfg = readMain(context)
    val now = clock()
    if (!keptUnread(context, MoreAlarms.MAIN_ID, cfg, now)) arm(context, MoreAlarms.MAIN_ID, cfg, lateSpec, now)
  }

  /** Null when it can't be read; [unreadable] then says so too. */
  private fun readMain(context: Context): AlarmConfig.Config? = runCatching { AlarmConfig.load(context) }
      .onFailure { Log.w(TAG, "the main alarm can't be read", it) }.getOrNull()

  /** Re-arms only the other alarms (each in its own slot); the main alarm and any snooze are left alone. */
  fun rescheduleMore(context: Context) = rescheduleMore(context, emptyMap()) { AlarmLedgerStore.now(context) }

  /** Read and armed under one lock: an overlapping call with an older list can't arm an old time last. */
  private fun rescheduleMore(context: Context, late: Map<Int, String>,
      clock: () -> AlarmLedger.Moment): Unit = synchronized(moreLock) {
    val more = runCatching { MoreAlarms.loadSettled(context) }.getOrDefault(emptyList())
    for (id in 1..MoreAlarms.MAX) {
      val cfg = more.firstOrNull { it.id == id }?.config
      val now = clock()
      if (!keptUnread(context, id, cfg, now)) arm(context, id, cfg, late[id], now)
    }
  }

  /**
   * True when [id] reads as off or gone only because its settings can't be read: in doubt it rings, so it is armed for
   * the time the ledger has (which already leaves out a skipped ring), at once if that has just passed.
   */
  private fun keptUnread(context: Context, id: Int, cfg: AlarmConfig.Config?, now: AlarmLedger.Moment): Boolean {
    if (cfg?.enabled == true) return false
    val armed = AlarmLedgerStore.load(context).armed[id] ?: return false
    if (now.wallMs - armed.atMs > AlarmLedger.LATE_MS || !unreadable(context, id)) return false
    Log.w(TAG, "alarm $id can't be read; it stays armed")
    val p = pi(context, armed.atMs, create = true, id = id) ?: return false
    AlarmRefusals.record(id, WakeAlarmClock.set(context, armed.atMs, p, AlarmSettingsActivity::class.java))
    return true
  }

  /**
   * The household turned every alarm off: also those [keptUnread] keeps. Each is saved as off before it is cancelled;
   * refused by the disk it stays armed, with an [AlarmNotSavedException]. Returns when they would have rung.
   */
  internal fun turnOffUnreadable(context: Context): List<Long> {
    val kept = AlarmLedgerStore.load(context).armed.values
        .filter { it.id in MoreAlarms.MAIN_ID..MoreAlarms.MAX && unreadable(context, it.id) }
    if (kept.any { it.id == MoreAlarms.MAIN_ID }) {
      try {
        AlarmConfig.setEnabled(context, false)
        armMain(context)
      } catch (e: Exception) {
        // One that can't even be opened is silenced all the same.
        if (e is AlarmNotSavedException || silenceUnreadable(context) == null) throw e
      }
    }
    if (kept.any { it.id != MoreAlarms.MAIN_ID }) {
      // A list that can't be read is saved as an empty one; one saved again meanwhile is not lost.
      MoreAlarms.edit(context, always = true) { it }
      rescheduleMore(context)
    }
    return kept.map { it.atMs }
  }

  /**
   * The household turned the main alarm off, but its settings can neither be read nor saved: it is no longer armed, nor
   * its snooze, and the ledger keeps it off until it is turned on again. False when the ledger can't be saved either: a
   * restart may bring it back. Null, and nothing changed, when its settings can be read.
   */
  internal fun silenceUnreadable(context: Context): Boolean? = synchronized(AlarmConfig.lock) {
    if (!AlarmConfig.unreadable(context)) return@synchronized null
    arm(context, MoreAlarms.MAIN_ID, null, now = AlarmLedgerStore.now(context))
    cancelSnooze(context, MoreAlarms.MAIN_ID)
    AlarmLedgerStore.saved(context) { it.turnedOff(MoreAlarms.MAIN_ID) }
  }

  internal fun unreadable(context: Context, id: Int): Boolean =
      if (id == MoreAlarms.MAIN_ID) AlarmConfig.unreadable(context) else MoreAlarms.unreadable(context)

  /** [id] as saved, once no save of it is under way: a change the disk is about to refuse is in memory for a moment. */
  internal fun settledConfig(context: Context, id: Int): AlarmConfig.Config? = locked(id) { savedConfig(context, id) }

  /**
   * Skips the ring at [atMs] of the repeating [alarm], both as the household saw them, and arms the following one now.
   * A pending snooze stays. If the disk refuses, nothing has changed and [AlarmNotSavedException] is thrown.
   */
  internal fun skipNext(context: Context, alarm: MoreAlarms.Alarm, atMs: Long,
      clock: () -> AlarmLedger.Moment = { AlarmLedgerStore.now(context) }): AlarmSkip.Outcome = locked(alarm.id) {
    val saved = savedConfig(context, alarm.id)
    val now = clock()
    // Read under the lock: [endSkips] takes it after the switch goes off, so it finds every skip saved before that.
    val refusal = if (AlarmSkipConfig.load(context).enabled) AlarmSkip.refusal(saved, alarm.config, atMs, now)
        else AlarmSkip.Refusal.SWITCHED_OFF
    when {
      refusal != null -> AlarmSkip.Outcome.Refused(refusal)
      // Skipped already: there is one ring to skip, and the following one is armed.
      settledSkip(context, alarm.id, saved, now) != null -> AlarmSkip.Outcome.Skipped(atMs, following(alarm, atMs, now))
      else -> skipRing(context, alarm, atMs, now, clock)
    }
  }

  /** Under [alarm]'s lock. Says Skipped only when the ring was cancelled before its time. */
  private fun skipRing(context: Context, alarm: MoreAlarms.Alarm, atMs: Long, now: AlarmLedger.Moment,
      clock: () -> AlarmLedger.Moment): AlarmSkip.Outcome {
    AlarmSkipStore.save(context, AlarmSkip.of(alarm.id, alarm.config, atMs, now))
    val intact = clock().wallMs >= atMs
    if (!intact) cancelArmed(context, alarm.id)
    if (intact || clock().wallMs >= atMs) {
      AlarmSkipStore.settle(context, alarm.id, null)
      // Its time came while it was being cancelled, so nobody knows whether it was delivered: ring now.
      if (!intact) arm(context, alarm.id, alarm.config, now = clock(), owedMs = atMs)
      return AlarmSkip.Outcome.Refused(AlarmSkip.Refusal.TOO_LATE)
    }
    // Until this is written a restart still rings: [settledSkip] believes the ledger.
    AlarmLedgerStore.edit(context) { it.withoutComing(alarm.id, now) }
    arm(context, alarm.id, alarm.config, now = clock())
    return AlarmSkip.Outcome.Skipped(atMs, following(alarm, atMs, now))
  }

  private fun following(alarm: MoreAlarms.Alarm, atMs: Long, now: AlarmLedger.Moment): Long? =
      AlarmSkip.nextRing(alarm.config, AlarmSkip.of(alarm.id, alarm.config, atMs, now), now)

  /**
   * [id]'s skipped ring rings after all, at once if its time came after this was called. If the disk refuses it is armed
   * all the same, and [SkipNotForgottenException] warns that a restart may bring the skip back.
   *
   * Known limit: undone in the last moment before its time, the ring may be armed for "now". If another call re-arms
   * this alarm in the milliseconds before Android delivers it, that ring is lost and the following one is armed.
   */
  internal fun undoSkip(context: Context, id: Int,
      clock: () -> AlarmLedger.Moment = { AlarmLedgerStore.now(context) }): AlarmSkip.Undone {
    // Both before the lock: waiting for it must not cost the ring, even if another call drops the skip meanwhile.
    val asked = AlarmSkipStore.load(context)[id] ?: return AlarmSkip.Undone.NOT_SKIPPED
    val tapped = clock()
    return locked(id) {
      val cfg = runCatching { savedConfig(context, id) }.onFailure { Log.w(TAG, "alarm $id can't be read", it) }.getOrNull()
      val owedMs = owed(asked, cfg, tapped)
      val counted = owedMs != null || (cfg != null && asked.undecided(cfg, tapped))
      val removed = runCatching { AlarmSkipStore.remove(context, id) }
      removed.onFailure { Log.w(TAG, "alarm $id: skip not removed from the disk", it) }
      // Kept only by its ledger entry ([keptUnread]), so that must stay.
      if (cfg?.enabled != true && unreadable(context, id))
        return@locked if (tapped.wallMs >= asked.atMs) AlarmSkip.Undone.TOO_LATE else AlarmSkip.Undone.NOT_SKIPPED
      AlarmLedgerStore.edit(context) { it.withoutComing(id, tapped) }
      arm(context, id, cfg, now = clock(), owedMs = owedMs)
      if (counted) removed.onFailure { throw SkipNotForgottenException(it) }
      when {
        counted -> AlarmSkip.Undone.RINGS
        tapped.wallMs >= asked.atMs -> AlarmSkip.Undone.TOO_LATE
        else -> AlarmSkip.Undone.NOT_SKIPPED
      }
    }
  }

  /** The household switched skipping off: every skipped ring is armed again. One failure doesn't stop the others. */
  internal fun endSkips(context: Context) {
    for (id in MoreAlarms.MAIN_ID..MoreAlarms.MAX) runCatching {
      if (locked(id) { id in AlarmSkipStore.load(context) }) undoSkip(context, id)
    }.onFailure { Log.w(TAG, "alarm $id: skip not ended cleanly; it no longer counts", it) }
  }

  /** The time [asked] kept quiet, when it was still [cfg]'s next ring at [then]. */
  private fun owed(asked: AlarmSkip?, cfg: AlarmConfig.Config?, then: AlarmLedger.Moment): Long? =
      asked?.takeIf { cfg != null && it.isNext(cfg, then) }?.atMs

  /**
   * Every save of alarm [id] by the household goes through here: whoever saves it expects it to ring, even at the same
   * time as before. [save] calls the function it is given just before it writes, so a power cut in between rings. If the
   * save is refused the skip is gone all the same and the old alarm rings. [reschedule] runs after the lock; null when
   * nothing changed, and then only a skipped ring is armed again.
   */
  internal fun <T> resaving(context: Context, id: Int, reschedule: (() -> Unit)?,
      clock: () -> AlarmLedger.Moment = { AlarmLedgerStore.now(context) }, save: (forgetSkip: () -> Unit) -> T): T {
    val asked = AlarmSkipStore.load(context)[id]
    val started = clock()
    var forgotten = false
    val saved = locked(id) {
      val result = runCatching { save { forgotten = forgetSkip(context, id) || asked != null || forgotten } }
      if (forgotten && (result.isFailure || reschedule == null)) {
        val cfg = savedConfig(context, id)
        val now = clock()
        if (!keptUnread(context, id, cfg, now)) arm(context, id, cfg, now = now, owedMs = owed(asked, cfg, started))
      }
      result
    }.getOrThrow()
    if (reschedule != null) {
      reschedule()
      if (forgotten) ringIfPassedOver(context, id, asked, started, clock)
    }
    return saved
  }

  /** The ring's time came between the save and the arming, which then armed the following one: ring now. */
  private fun ringIfPassedOver(context: Context, id: Int, asked: AlarmSkip?, started: AlarmLedger.Moment,
      clock: () -> AlarmLedger.Moment) {
    locked(id) {
      val cfg = savedConfig(context, id)
      val owedMs = owed(asked, cfg, started)
      val armedMs = AlarmLedgerStore.load(context).armed[id]?.atMs
      if (owedMs != null && armedMs != owedMs && AlarmRinging.current()?.id != id)
        arm(context, id, cfg, now = clock(), owedMs = owedMs)
    }
  }

  /** True when there was one. Also called once [id] has rung: a skip still kept then was set by a clock that was wrong. */
  internal fun forgetSkip(context: Context, id: Int): Boolean = locked(id) {
    val stored = id in AlarmSkipStore.load(context)
    if (stored) AlarmSkipStore.settle(context, id, null)
    stored
  }

  /** For each of [alarms]: the ring it skips, if any, and the next one that will be heard (none when Android refused it). */
  internal fun upcoming(context: Context, alarms: List<MoreAlarms.Alarm> = ShownAlarm.all(context),
      nowMs: Long = System.currentTimeMillis()): List<AlarmSkip.Upcoming> {
    val skips = if (AlarmSkipConfig.load(context).enabled) AlarmSkipStore.load(context) else emptyMap()
    if (skips.isEmpty()) return alarms.map { heard(AlarmSkip.plain(it, nowMs)) }
    val now = AlarmLedgerStore.now(context)
    return alarms.map { heard(AlarmSkip.upcoming(it, skips[it.id], now)) }
  }

  private fun heard(u: AlarmSkip.Upcoming) = if (AlarmRefusals.refused(u.alarm.id)) u.copy(nextMs = null) else u

  /** Under the lock [id] is armed with, so a skip and a re-arm never overlap. */
  private fun <T> locked(id: Int, block: () -> T): T =
      synchronized(if (id == MoreAlarms.MAIN_ID) AlarmConfig.lock else moreLock) { block() }

  private fun savedConfig(context: Context, id: Int): AlarmConfig.Config? =
      if (id == MoreAlarms.MAIN_ID) AlarmConfig.load(context)
      else MoreAlarms.loadSettled(context).firstOrNull { it.id == id }?.config

  /**
   * [id]'s skip if it still counts (never with [AlarmSkipConfig] off); one that doesn't is deleted here, except while the clock isn't set
   * ([AlarmSkip.undecided]): that one is kept but the alarm rings. When the ledger says the skipped ring itself was
   * armed, the skip was never finished or its undo didn't reach the disk: it doesn't count.
   */
  private fun settledSkip(context: Context, id: Int, cfg: AlarmConfig.Config?, now: AlarmLedger.Moment): AlarmSkip? {
    AlarmSkipStore.retry(context)
    val stored = AlarmSkipStore.load(context)[id] ?: return null
    val armedAnyway = AlarmLedgerStore.load(context).armed[id]?.let { it.atMs == stored.atMs && it.spec == stored.spec } == true
    val mayCount = !armedAnyway && AlarmSkipConfig.load(context).enabled
    if (cfg != null && mayCount && stored.undecided(cfg, now)) return null
    val kept = if (cfg != null && mayCount && stored.isNext(cfg, now)) stored.anchored(now) else null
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
   * App start, boot or a clock change: saves damaged alarms again ([repairDamaged]), brings back pending snoozes, rings
   * what was jumped over a moment ago, reports what was missed while the Portal was off, and arms every alarm's next time.
   */
  fun recover(context: Context): Unit = recover(context) { AlarmLedgerStore.now(context) }

  internal fun recover(context: Context, clock: () -> AlarmLedger.Moment) {
    // It must not stop the alarms from being armed; [SunriseScheduler.arm] keeps an unreadable light as it was armed.
    val light = AlarmLedgerStore.load(context).armed[WakeLightState.LEDGER_ID]
    val sunrise = runCatching { SunriseConfig.load(context) }
        .onFailure { Log.w(TAG, "the sunrise light can't be read", it) }.getOrNull()
    val read = specsOn(context)
    val on = (if (repairDamaged(context, read.keys)) specsOn(context) else read) +
        lightSpec(context, sunrise, light)?.let { mapOf(WakeLightState.LEDGER_ID to it) }.orEmpty()
    val now = clock()
    var recovery = AlarmLedger.Recovery(AlarmLedger(), emptyMap(), emptySet())
    val before = AlarmLedgerStore.load(context)
    // Only the old ones: [keptUnread] rings one that was due a moment ago.
    val unread = before.armed.keys.filter { it in MoreAlarms.MAIN_ID..MoreAlarms.MAX && it !in on && unreadable(context, it) }.toSet()
    // A light that waited for a call when the app went down. In this process it still waits.
    val lostLight = before.lightWaiting?.takeUnless { SunriseReceiver.waits }
    val lightWanted = lostLight != null && !SunriseConfig.turnedOff(context)
    AlarmLedgerStore.edit(context) { saved ->
      val ledger = lostLight?.let { saved.lightDone(it, missed = lightWanted) } ?: saved
      ledger.missedUnread(unread, now).recovered(now, on, ringLive = AlarmRinging.current() != null).also { recovery = it }.ledger
    }
    recovery.snoozeDelays.forEach { (id, delay) ->
      armSnooze(context, id, recovery.ledger.snoozes[id]?.label ?: "Alarm", delay)
    }
    // With the time and days that were late: one saved again since then gets its new time instead.
    val late = on.filterKeys { it in recovery.late }
    armMain(context, late[MoreAlarms.MAIN_ID], clock)
    rescheduleMore(context, late, clock)
    SunriseScheduler.arm(context, late = WakeLightState.LEDGER_ID in recovery.late, armed = light)
    if (recovery.ledger.missed.any { it !in before.missed }) MissedAlarms.notify(context, recovery.ledger)
    for (name in listOf(AlarmConfig.PREFS, MoreAlarms.PREFS, SunriseConfig.PREFS)) UnreadableFiles.forgetGood(context, name)
  }

  /** The spec of the sunrise light when it is on, or when it can't be read but is [armed]; else null. */
  private fun lightSpec(context: Context, saved: SunriseConfig.Config?, armed: AlarmLedger.Armed?): String? = when {
    saved?.enabled == true -> AlarmLedger.spec(saved)
    armed != null && SunriseConfig.unreadable(context) -> armed.spec
    else -> null
  }

  /** Every alarm that is on, by id. Read one by one, so one that can't be read doesn't hide the others or stop the app. */
  private fun specsOn(context: Context): Map<Int, String> {
    val main = readMain(context)?.let { MoreAlarms.Alarm(MoreAlarms.MAIN_ID, it) }
    val more = runCatching { MoreAlarms.load(context) }
        .onFailure { Log.w(TAG, "the other alarms can't be read", it) }.getOrDefault(emptyList())
    return (listOfNotNull(main) + more).filter { it.config.enabled }.associate { it.id to AlarmLedger.spec(it.config) }
  }

  /**
   * Alarms the ledger has armed but that aren't among those [on]: if that is because their settings are damaged, they
   * are saved again from the ledger, and from then on are alarms like any other. Settings that can be read always win.
   * Only here, because a file is found damaged when the app starts. True when something was saved.
   */
  private fun repairDamaged(context: Context, on: Set<Int>): Boolean {
    val off = AlarmLedgerStore.load(context).armed.keys.filter { it in MoreAlarms.MAIN_ID..MoreAlarms.MAX && it !in on }
    val main = MoreAlarms.MAIN_ID in off && repaired(context, MoreAlarms.MAIN_ID..MoreAlarms.MAIN_ID)
    val more = off.any { it != MoreAlarms.MAIN_ID } && repaired(context, 1..MoreAlarms.MAX)
    return main || more
  }

  /**
   * [ids] are the alarms of one settings file, saved again together or not at all: a list saved without one of them would
   * turn that one off. False when they aren't damaged, or can't be saved or told from the ledger; then [keptUnread] keeps
   * what is armed.
   */
  private fun repaired(context: Context, ids: IntRange): Boolean = runCatching {
    locked(ids.first) {
      val armed = AlarmLedgerStore.load(context).armed.values.filter { it.id in ids }
      val alarms = armed.mapNotNull { a -> AlarmLedger.config(a)?.let { MoreAlarms.Alarm(a.id, it) } }
      when {
        alarms.isEmpty() || alarms.size != armed.size -> false
        ids.first == MoreAlarms.MAIN_ID -> AlarmConfig.repair(context, alarms.single().config)
        else -> MoreAlarms.repair(context, alarms)
      }
    }
  }.onSuccess { if (it) Log.w(TAG, "damaged alarms $ids saved again from the ledger") }
      .onFailure { Log.w(TAG, "damaged alarms $ids not saved again; what is armed stays", it) }.getOrDefault(false)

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

  private fun cancelArmed(context: Context, id: Int) {
    pi(context, 0L, create = false, id = id)?.let { alarms(context).cancel(it); it.cancel() }
  }

  /**
   * Arms [id]'s next time that isn't skipped, or at once when it is still the alarm that was late ([lateSpec]). [owedMs]
   * is a skipped ring given back: armed for its time, or at once if that has just passed. A null or disabled [cfg] only
   * cancels it.
   */
  private fun arm(context: Context, id: Int, cfg: AlarmConfig.Config?, lateSpec: String? = null,
      now: AlarmLedger.Moment, owedMs: Long? = null) {
    cancelArmed(context, id)
    val late = cfg != null && lateSpec == AlarmLedger.spec(cfg)
    val skip = settledSkip(context, id, cfg, now)
    val at = cfg?.let { AlarmSkip.nextRing(it, skip, now) }
        ?.let { if (late) now.wallMs else owedMs?.coerceAtLeast(now.wallMs) ?: it }
    AlarmLedgerStore.edit(context) {
      it.armedFor(id, cfg?.label.orEmpty(), cfg?.let(AlarmLedger::spec).orEmpty(), at, now)
    }
    if (at == null) return AlarmRefusals.record(id, null)
    val p = pi(context, at, create = true, id = id) ?: return
    AlarmRefusals.record(id, WakeAlarmClock.set(context, at, p, AlarmSettingsActivity::class.java))
  }
}

/** The system's alarm-clock alarm: on time even on an unplugged Portal in deep sleep, unlike the "while idle" kinds. */
internal object WakeAlarmClock {
  /** Says how far Android took it, so that nothing is shown as on that won't ring. */
  fun set(context: Context, atMs: Long, fire: PendingIntent, settings: Class<*>): AlarmArmed {
    val am = context.getSystemService(AlarmManager::class.java)
    return runCatching {
      val show = PendingIntent.getActivity(context, 0, Intent(context, settings), PendingIntent.FLAG_IMMUTABLE)
      am.setAlarmClock(AlarmManager.AlarmClockInfo(atMs, show), fire)
      AlarmArmed.ON_TIME
    }.recoverCatching {
      Log.w(TAG, "alarm clock refused; using an exact alarm", it)
      am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, fire)
      AlarmArmed.ON_TIME
    }.recoverCatching {
      am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, fire)
      AlarmArmed.MAYBE_LATE
    }.onFailure { Log.w(TAG, "alarm not armed", it) }.getOrDefault(AlarmArmed.REFUSED)
  }

  private const val TAG = "ImmortalAlarm"
}
