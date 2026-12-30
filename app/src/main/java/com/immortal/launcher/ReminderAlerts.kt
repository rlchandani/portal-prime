/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.util.TimeZone
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Announces due reminders on THIS Portal (every Portal runs its own, from the same replica):
 * a Home banner, plus a chime only per [ReminderDue.decide] — never in quiet hours, and for a
 * person's reminder only where that person is recognised. A person who walks up while their
 * banner is still showing gets the chime then. What was announced is remembered per due moment
 * (in prefs), so a restart doesn't ring again. Main thread only.
 */
internal object ReminderAlerts {
  private const val TAG = "HearthpaneReminders"
  internal const val PREFS = "hearthpane_reminder_alerts"
  private const val KEY = "announced"
  private const val KEY_RESTORED = "restored_ms"
  /** A banner nobody acts on hides after this long. */
  const val SHOW_MS = 10 * 60_000L
  /** Re-check at least this often (clock changes, a missed post while dozing). */
  private const val MAX_WAIT_MS = 5 * 60_000L

  data class Alert(val moment: ReminderMoment, val shownAtMs: Long, val chimed: Boolean)

  private val main by lazy { Handler(Looper.getMainLooper()) }
  private val mutable = MutableStateFlow<Alert?>(null)
  val alert: StateFlow<Alert?> = mutable.asStateFlow()
  private var waiting: List<ReminderMoment> = emptyList()
  private var announced: Set<String> = emptySet()
  /** When reminders were last restored from a backup; what was due by then is over. */
  private var restoredMs = 0L
  private var app: Context? = null
  private val tick = Runnable { check() }
  /** Who is on this Portal's Home; replaced in tests. */
  internal var who: () -> WhosThereUi = { WhosThere.state.value }

  fun start(context: Context) = main.post {
    if (app != null) return@post
    val c = context.applicationContext
    app = c
    announced = saved(c)
    restoredMs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_RESTORED, 0L)
    check()
    Log.i(StartupTimes.TAG, "startup_alerts since_process_ms=${SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()}")
  }

  /** Store listener: a new or edited due time re-arms; one done, deleted or moved elsewhere clears its banner. */
  fun onChanged() = main.post { check() }

  fun onChanged(context: Context, source: ReminderStore.Source) {
    if (source == ReminderStore.Source.RESTORE) onRestored(context) else onChanged()
  }

  fun onChanged(context: Context, before: ReminderState, after: ReminderState, source: ReminderStore.Source) {
    val late = if (source == ReminderStore.Source.RESTORE) emptySet() else ReminderMoment.backTooLate(before, after, ReminderStore.clock())
    if (late.isEmpty()) onChanged(context, source)
    else main.post {
      val c = context.applicationContext
      remember(c, saved(c) + announced + late)
      check()
    }
  }

  private fun saved(c: Context): Set<String> =
      c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY, emptySet()).orEmpty().toSet()

  /**
   * Reminders came back from a backup: what was due before now makes no banner and no sound any more, here or after a
   * restart; lists still say Overdue. A time and not a list of moments, because the other Portals may then move a restored
   * reminder back to a later time that has passed as well.
   */
  private fun onRestored(context: Context) = main.post {
    val c = context.applicationContext
    restoredMs = ReminderStore.clock()
    c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_RESTORED, restoredMs).apply()
    waiting = emptyList()
    mutable.value = null
    check()
  }

  /** Who's there? changed: the owner may have just walked up to a silent banner. */
  fun onWhoChanged(ui: WhosThereUi) = main.post {
    val c = app ?: return@post
    val a = mutable.value ?: return@post
    if (a.chimed) return@post
    val r = a.moment.reminderIn(ReminderStore.current(c)) ?: return@post
    if (decision(c, r, ui).sound) {
      mutable.value = a.copy(chimed = true)
      sound(c, r, ui)
    }
  }

  /** Hides [a] here, if it is still up ([ReminderTurns.answered]). */
  fun dismiss(a: Alert) = main.post {
    val c = app ?: return@post
    val s = ReminderStore.current(c)
    show(c, s, turns().answered(a.moment, s, ReminderStore.clock()))
  }

  /** Ticks [a]'s reminder off (any thread but main: it writes the store). Refused, it is still to do and the banner stays. */
  fun markDone(context: Context, a: Alert): ReminderResult {
    val r = attempt("done") { RemindersFeature.setDone(context, a.moment.id, true) }
    if (r is ReminderResult.Ok) dismiss(a)
    return r
  }

  /**
   * Puts [a]'s reminder off (any thread but main: it writes the store). The banner leaves by itself once the store has
   * the new time ([onChanged]); a refusal is for the banner to tell ([ReminderBannerState.answered]).
   */
  fun later(context: Context, a: Alert, later: ReminderLater): ReminderResult =
      attempt("put off") { RemindersFeature.later(context, a.moment, later.delayMs) }

  private fun attempt(what: String, change: () -> ReminderResult): ReminderResult {
    val r = runCatching(change).getOrElse { ReminderResult.Refused(it.javaClass.simpleName) }
    if (r is ReminderResult.Refused) Log.w(TAG, "reminder not $what: ${r.code}")
    return r
  }

  /** Whether the banner may show [r]'s title right now. */
  fun showsTitle(r: Reminder, ui: WhosThereUi): Boolean = ReminderDue.decide(r, false, ownerHere(r, ui), ui.hidePrivate).showTitle

  private fun check() {
    val c = app ?: return
    main.removeCallbacks(tick)
    val now = ReminderStore.clock()
    val s = ReminderStore.current(c)
    val next = turns().check(s, now, restoredMs)
    show(c, s, next)
    val wait = ((ReminderDue.nextDue(s, now) ?: Long.MAX_VALUE) - now).coerceIn(1_000L, MAX_WAIT_MS)
    main.postDelayed(tick, wait)
  }

  private fun turns() = ReminderTurns(mutable.value, waiting, announced)

  /** Puts [next] on the banner; one that wasn't there yet makes its sound, if it has one here. */
  private fun show(c: Context, s: ReminderState, next: ReminderTurns) {
    val waited = next.shown?.moment in waiting
    waiting = next.waiting
    if (next.announced != announced) remember(c, next.announced)
    val a = next.shown
    if (a == mutable.value) return
    val r = a?.moment?.reminderIn(s)
    if (a == null || r == null) { mutable.value = null; return }
    logShown(c, a, waited)
    val ui = who()
    val sound = decision(c, r, ui).sound
    mutable.value = a.copy(chimed = sound)
    if (sound) sound(c, r, ui)
  }

  /**
   * How late a reminder came, and whether the Portal slept: only its times, never what it says. One that [waited]
   * behind another on the banner is late for that reason. `slept_ms`: all the time the processor slept since the Portal
   * started; the main thread's posts stand still for just that long.
   */
  private fun logShown(c: Context, a: Alert, waited: Boolean) {
    val power = c.getSystemService(PowerManager::class.java)
    Log.i(TAG, "reminder shown planned_ms=${a.moment.dueMs} shown_ms=${a.shownAtMs} late_ms=${a.shownAtMs - a.moment.dueMs} " +
        "waited=$waited screen_on=${power?.isInteractive} doze=${power?.isDeviceIdleMode} " +
        "slept_ms=${SystemClock.elapsedRealtime() - SystemClock.uptimeMillis()}")
  }

  /** As after the process was started anew; what was announced stays on disk. */
  internal fun restartForTest() {
    app = null
    mutable.value = null
    waiting = emptyList()
    announced = emptySet()
    restoredMs = 0L
  }

  private fun decision(c: Context, r: Reminder, ui: WhosThereUi): ReminderDue.Decision =
      ReminderDue.decide(r, quiet(c), ownerHere(r, ui), ui.hidePrivate)

  private fun ownerHere(r: Reminder, ui: WhosThereUi): Boolean {
    val view = ui.view as? WhosThereView.Personal ?: return false
    val owner = ui.owner ?: return false
    return !view.confirm && ReminderVisibility.belongsTo(r, owner, ui.people)
  }

  /** The chime, and the title spoken only when it's household or not private. */
  private fun sound(c: Context, r: Reminder, ui: WhosThereUi) {
    runCatching {
      ChimePlayer.playChime(c)
      if (!r.private) main.postDelayed({ ChimePlayer.announce(c, "Reminder: ${r.title}") }, SPEAK_AFTER_MS)
    }.onFailure { Log.w(TAG, "reminder chime failed", it) }
    Log.i(TAG, "reminder chimed (household=${r.household}, owner here=${ownerHere(r, ui)})")
  }

  private fun quiet(c: Context): Boolean = runCatching {
    DinnerQuiet.isQuiet(ChimeConfig.load(c), ReminderStore.clock(), TimeZone.getDefault())
  }.getOrDefault(true) // unreadable settings: fail safe, stay silent

  private fun remember(c: Context, keys: Set<String>) {
    announced = keys
    c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putStringSet(KEY, announced).apply()
  }

  private const val SPEAK_AFTER_MS = 1_600L
}
