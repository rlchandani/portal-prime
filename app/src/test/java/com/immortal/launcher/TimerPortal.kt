/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.AlarmManager
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import org.mockito.ArgumentCaptor
import org.mockito.Mockito

/**
 * One Portal with its real household timers, saved lists and alarms, over [AlarmTestDevice]. [nowMs] is its clock, and
 * what the timers do in the background happens at once. Give every test its own timer ids: rings are remembered.
 */
internal class TimerPortal(var nowMs: Long) {
  val device = AlarmTestDevice()
  val context get() = device.context

  fun use(block: TimerPortal.() -> Unit) {
    val clock = SharedTimers.clock
    val background = EndedTimers.background
    SharedTimers.clock = { nowMs }
    EndedTimers.background = { it() }
    val self = this
    try {
      Mockito.mockStatic(Uri::class.java).use { device.use { forget(); self.block() } }
    } finally {
      forget()
      RemoteCompanionStore.forgetCachedId()
      SharedTimers.clock = clock
      EndedTimers.background = background
    }
  }

  /** A new process: only what is saved is left. */
  fun forget() {
    field<MutableStateFlow<List<SharedTimer>>>(SharedTimers::class.java, "mutable").value = emptyList()
    SharedTimers::class.java.getDeclaredField("loaded").apply { isAccessible = true }.set(null, false)
    field<MutableStateFlow<EndedTimers.Known?>>(EndedTimers::class.java, "mutable").value = null
    ClockTrust::class.java.getDeclaredField("waiting").apply { isAccessible = true }.set(null, false)
    ClockTrust::class.java.getDeclaredField("jump").apply { isAccessible = true }.set(null, null)
    field<MutableSet<String>>(TimerConfig::class.java, "measuredHere").clear()
    field<OwnerMemo>(RemoteCompanionStore::class.java, "knownId").remember(context, SELF)
  }

  /** A running timer of this Portal, saved and armed. */
  fun running(id: String, name: String, endAtMs: Long): SharedTimer {
    val timer = SharedTimerOps.create(id, name, "Kitchen", SELF, 10 * 60_000L, endAtMs - 10 * 60_000L, SELF)!!
    return checkNotNull(SharedTimers.commit(context, timer, SharedTimerWire.SET, broadcast = false))
  }

  /** The app starts, [sinceBootMs] after the power came back, with the clock at [atMs]. */
  fun boot(atMs: Long, sinceBootMs: Long = 40_000L) {
    nowMs = atMs
    device.reboot()
    device.elapsedMs = sinceBootMs
    startApp()
  }

  /** The app's process starts, with what is saved. */
  fun startApp() {
    forget()
    ClockTrust.start(context)
    TimerConfig.rearmAll(context)
    SharedTimerStartup.reconcile(context)
  }

  /** The network sets the clock. */
  fun setClock(toMs: Long) {
    nowMs = toMs
    val intent = Mockito.mock(Intent::class.java)
    Mockito.`when`(intent.action).thenReturn(Intent.ACTION_TIME_CHANGED)
    ClockChangeReceiver().onReceive(context, intent)
  }

  /** Two minutes went by and nothing set the clock. */
  fun nobodySetsTheClock() {
    val over = ArgumentCaptor.forClass(AlarmManager.OnAlarmListener::class.java)
    Mockito.verify(context.getSystemService(AlarmManager::class.java), Mockito.atLeastOnce()).setExact(
        Mockito.eq(AlarmManager.ELAPSED_REALTIME_WAKEUP), Mockito.eq(ClockTrust.WAIT_MS), Mockito.anyString(), over.capture(), Mockito.any())
    nowMs += ClockTrust.WAIT_MS - device.elapsedMs
    device.elapsedMs = ClockTrust.WAIT_MS
    over.value.onAlarm()
  }

  private fun code(id: String) = (id.hashCode() and 0x7FFFFFFF) or 1

  /** When [id]'s alarm is set for. */
  fun armedAt(id: String): Long? = device.armed[code(id)]?.atMs

  /** Android delivers [id]'s alarm, if there is one and its time has come. */
  fun deliver(id: String) {
    if ((armedAt(id) ?: return) > nowMs) return
    device.armed.remove(code(id))
    val intent = Mockito.mock(Intent::class.java)
    Mockito.`when`(intent.action).thenReturn(TimerScheduler.ACTION_FIRE)
    Mockito.`when`(intent.getStringExtra(TimerScheduler.EXTRA_ID)).thenReturn(id)
    TimerReceiver().onReceive(context, intent)
  }

  fun timer(id: String): SharedTimer? = SharedTimers.snapshot(context).firstOrNull { it.id == id }

  /** The names in Home's silent line. */
  fun told(): List<String> =
      EndedTimers.shown(EndedTimers.known.value?.timers.orEmpty(), SharedTimers.snapshot(context), nowMs).map { it.name }

  @Suppress("UNCHECKED_CAST")
  private fun <T> field(owner: Class<*>, name: String): T = owner.getDeclaredField(name).apply { isAccessible = true }.get(null) as T

  companion object { const val SELF = "kitchen-id" }
}
