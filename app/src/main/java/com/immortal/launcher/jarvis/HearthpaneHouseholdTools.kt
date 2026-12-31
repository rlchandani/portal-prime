/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.immortal.launcher.AlarmConfig
import com.immortal.launcher.AlarmLedgerStore
import com.immortal.launcher.AlarmRinging
import com.immortal.launcher.AlarmScheduler
import com.immortal.launcher.BriefingActivity
import com.immortal.launcher.BriefingConfig
import com.immortal.launcher.BriefingInputs
import com.immortal.launcher.BriefingLoader
import com.immortal.launcher.BriefingPart
import com.immortal.launcher.BriefingPolicy
import com.immortal.launcher.CalendarFeed
import com.immortal.launcher.CallKind
import com.immortal.launcher.Calling
import com.immortal.launcher.CallingStore
import com.immortal.launcher.CcJarvisHome
import com.immortal.launcher.ChimeConfig
import com.immortal.launcher.ChoreStore
import com.immortal.launcher.CountdownConfig
import com.immortal.launcher.DinnerCall
import com.immortal.launcher.GuestMode
import com.immortal.launcher.GuestPolicy
import com.immortal.launcher.HomeWidgetStore
import com.immortal.launcher.HouseholdListStore
import com.immortal.launcher.HouseholdListSync
import com.immortal.launcher.ImmortalSettings
import com.immortal.launcher.MoreAlarms
import com.immortal.launcher.SharedTimers
import com.immortal.launcher.GuestContent
import com.immortal.launcher.ShownAlarm
import com.immortal.launcher.ToolsAlarmEdits
import com.immortal.launcher.WhosThere
import com.immortal.launcher.WhosThereView
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/**
 * Binds the household tools ([HearthpaneAnnounce], [HearthpaneLists], [HearthpaneAlarms], [HearthpaneTimers],
 * [HearthpaneRoutines], [HearthpaneBriefing], [HearthpaneCall], [HearthpaneCountdowns], [HearthpaneChores]) to Hearthpane's live features. Runs on the provider's binder thread, inside Jarvis's 5 s tool
 * timeout: the briefing's network sources get [NETWORK_BUDGET_MS] together, an announcement waits up to
 * [AnnounceAnswers.MAX_WAIT_MS] for the rooms' answers, and a call is placed on the main thread.
 */
internal object HearthpaneHouseholdTools {
  private const val TAG = "HearthpaneTools"
  private const val NETWORK_BUDGET_MS = 3_000L
  private const val MAIN_WAIT_MS = 1_000L
  private val io = Executors.newCachedThreadPool { r -> Thread(r, "hearthpane-jarvis-io").apply { isDaemon = true } }

  fun build(context: Context): Map<String, (String?) -> JSONObject> {
    val ctx = context.applicationContext
    val use24 = { ImmortalSettings.use24HourClock(ctx) }
    val announce = HearthpaneAnnounce(
        ready = { DinnerCall.householdReady(ctx) }, selfId = { DinnerCall.selfId(ctx) }, selfName = { DinnerCall.selfName(ctx) },
        peers = { DinnerCall.peers.value }, send = { m, rooms -> DinnerCall.sendFromPortal(ctx, m, rooms) },
        await = { id, lost, maxMs ->
          AnnounceAnswers.await(DinnerCall.book, id, onMain = Looper.myLooper() == Looper.getMainLooper(), maxMs = maxMs, lost = lost)
        },
        nowMs = { DinnerCall.clock() },
        elapsedMs = ToolCallClock.provider::elapsedMs,
        hello = { DinnerCall.hello(ctx) })
    val lists = HearthpaneLists(
        state = { HouseholdListStore.current(ctx) },
        edit = { op -> HouseholdListStore.edit(ctx, op) },
        by = { HouseholdListSync.selfName(ctx) }, now = { HouseholdListStore.clock() },
        hidden = { GuestMode.hides(GuestContent.HOUSEHOLD_LIST) })
    val alarms = HearthpaneAlarms(alarmBook(ctx), use24 = use24)
    val briefing = HearthpaneBriefing(inputs = { briefingInputs(ctx) }, open = { BriefingActivity.open(ctx) },
        hides = { GuestMode.hides(it) }, readsAloud = { readsAloud(ctx) })
    val call = HearthpaneCall(
        ready = { Calling.ready(ctx) }, selfName = { Calling.selfName(ctx) },
        peers = { CallingStore.peers.value }, busy = { Calling.state.value.busy },
        dial = { id, video -> onMain(false) { Calling.dial(ctx, id, CallKind.CALL, video) } })
    val timers = HearthpaneTimers(
        timers = { SharedTimers.snapshot(ctx) },
        start = { name, ms -> SharedTimers.start(ctx, name, ms) },
        act = { action, id -> SharedTimers.act(ctx, action, id) is SharedTimers.ActResult.Changed },
        here = { SharedTimers.selfName(ctx) })
    val routines = HearthpaneRoutines(
        saved = { HomeRoutines.load(ctx) }, save = { HomeRoutines.save(ctx, it) },
        home = { requests -> CcJarvisHome.runBatch(ctx, requests) }, nextAlarm = alarms::nextSpoken)
    val countdowns = HearthpaneCountdowns(saved = { CountdownConfig.readSaved(ctx) },
        hidden = { GuestPolicy.hidesHomeWidget(HomeWidgetStore.KIND_COUNTDOWN) })
    val chores = HearthpaneChores(state = { ChoreStore.current(ctx) }, today = { ChoreStore.today() },
        lost = { ChoreStore.lostSome(ctx) }, guests = { GuestMode.isOn() },
        onHome = { GuestPolicy.showsOnHome(HomeWidgetStore.KIND_CHORES, HomeWidgetStore.load(ctx)) }, me = ::personHere)
    return mapOf(
        HearthpaneAnnounce.NAME to announce::invoke,
        HearthpaneRoutines.NAME to routines::invoke,
        HearthpaneTimers.NAME to timers::invoke,
        HearthpaneLists.NAME to lists::invoke,
        HearthpaneAlarms.NAME to alarms::invoke,
        HearthpaneBriefing.NAME to briefing::invoke,
        HearthpaneCall.NAME to call::invoke,
        HearthpaneCountdowns.NAME to countdowns::invoke,
        HearthpaneChores.NAME to chores::invoke,
    )
  }

  /** The name of the person whose own Home is showing; null while nobody is, or while it still asks "is this you?". */
  private fun personHere(): String? {
    val ui = WhosThere.state.value
    val view = ui.view as? WhosThereView.Personal ?: return null
    return if (view.confirm) null else ui.owner?.name
  }

  /** The Portal's alarms: the main one in [AlarmConfig], the others in [MoreAlarms]; ring actions on the main thread. */
  internal fun alarmBook(ctx: Context): AlarmBook = object : AlarmBook {
    override fun all() = MoreAlarms.all(ctx)
    override fun upcoming(alarm: MoreAlarms.Alarm, nowMs: Long, zone: java.util.TimeZone) =
        AlarmScheduler.upcoming(ctx, listOf(alarm), nowMs).single()
    override fun save(alarm: MoreAlarms.Alarm) {
      val main = alarm.id == MoreAlarms.MAIN_ID
      AlarmScheduler.resaving<Unit>(ctx, alarm.id,
          reschedule = { if (main) AlarmScheduler.reschedule(ctx) else AlarmScheduler.rescheduleMore(ctx) }) { forgetSkip ->
        forgetSkip()
        if (main) AlarmConfig.save(ctx, alarm.config) else MoreAlarms.edit(ctx) { MoreAlarms.put(it, alarm) }
      }
    }
    override fun remove(id: Int) {
      if (id == MoreAlarms.MAIN_ID && AlarmConfig.unreadable(ctx)) {
        ToolsAlarmEdits.turn(ctx, on = false)
      } else if (id == MoreAlarms.MAIN_ID) {
        AlarmConfig.save(ctx, AlarmConfig.load(ctx).copy(enabled = false)); AlarmScheduler.reschedule(ctx, cancelSnooze = true)
      } else {
        MoreAlarms.edit(ctx) { all -> all.filterNot { it.id == id } }
        AlarmScheduler.cancelSnooze(ctx, id); AlarmScheduler.rescheduleMore(ctx)
      }
    }
    override fun unread() = ShownAlarm.unread(ctx)
    override fun wouldLose(id: Int) = if (id == MoreAlarms.MAIN_ID) AlarmConfig.wouldLose(ctx) else MoreAlarms.wouldLose(ctx)
    override fun turnOffUnreadable() = AlarmScheduler.turnOffUnreadable(ctx)
    override fun offUntilRestart() = AlarmLedgerStore.offUntilRestart(ctx, MoreAlarms.MAIN_ID)
    override fun ringing() = AlarmRinging.current()
    override fun snoozed() = AlarmLedgerStore.load(ctx).snoozes.values.sortedBy { it.atMs }
    override fun cancelSnooze(id: Int) = AlarmScheduler.cancelSnooze(ctx, id)
    override fun missed() = AlarmLedgerStore.load(ctx).recentMissed(System.currentTimeMillis())
    override fun snooze(minutes: Int) = onMain(null) { AlarmRinging.snooze(ctx, minutes) }
    override fun dismiss() = onMain(null) { AlarmRinging.dismiss(ctx) }
  }

  /** The household briefing's inputs: the quick local ones, plus weather and calendar if they answer in time. */
  private fun briefingInputs(ctx: Context): BriefingInputs {
    val now = System.currentTimeMillis()
    val weather = io.submit<Any?> { BriefingLoader.weather(ctx) }
    val events = io.submit<Any?> { BriefingLoader.events(ctx, now) }
    val local = BriefingLoader.local(ctx, now)
    val deadline = System.currentTimeMillis() + NETWORK_BUDGET_MS
    fun <T> within(f: java.util.concurrent.Future<Any?>): BriefingPart<T> = runCatching {
      @Suppress("UNCHECKED_CAST")
      BriefingPart.Ready(f.get(maxOf(0, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS) as T)
    }.getOrElse { f.cancel(true); Log.i(TAG, "briefing source late: ${it.javaClass.simpleName}"); BriefingPart.Loading }
    val known = local.copy(weather = within(weather))
    return when (val calendar = within<CalendarFeed.Result?>(events)) {
      BriefingPart.Loading -> known
      is BriefingPart.Ready -> known.withCalendar(calendar.value)
    }
  }

  private fun readsAloud(ctx: Context): Boolean = runCatching {
    BriefingConfig.load(ctx).speak &&
        !ChimeConfig.isQuietNow(ctx, BriefingPolicy.minuteOfDay(System.currentTimeMillis(), TimeZone.getDefault()))
  }.getOrDefault(false)

  /** Runs [block] on the main thread and waits briefly for its answer ([late] if it didn't run in time). */
  private fun <T> onMain(late: T, block: () -> T): T {
    if (Looper.myLooper() == Looper.getMainLooper()) return block()
    val task = FutureTask(block)
    Handler(Looper.getMainLooper()).post(task)
    return runCatching { task.get(MAIN_WAIT_MS, TimeUnit.MILLISECONDS) }.getOrElse {
      task.cancel(false) // never let a late action happen after we've answered that it didn't
      Log.w(TAG, "main-thread action didn't finish in time", it); late
    }
  }
}
