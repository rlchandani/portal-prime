/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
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
    field<OwnerMemo>(RemoteCompanionStore::class.java, "knownId").remember(context, SELF)
  }

  /** A running timer of this Portal, saved and armed. */
  fun running(id: String, name: String, endAtMs: Long): SharedTimer {
    val timer = SharedTimerOps.create(id, name, "Kitchen", SELF, 10 * 60_000L, endAtMs - 10 * 60_000L, SELF)!!
    return checkNotNull(SharedTimers.commit(context, timer, SharedTimerWire.SET, broadcast = false))
  }

  fun timer(id: String): SharedTimer? = SharedTimers.snapshot(context).firstOrNull { it.id == id }

  /** The names in Home's silent line. */
  fun told(): List<String> =
      EndedTimers.shown(EndedTimers.known.value?.timers.orEmpty(), SharedTimers.snapshot(context), nowMs).map { it.name }

  @Suppress("UNCHECKED_CAST")
  private fun <T> field(owner: Class<*>, name: String): T = owner.getDeclaredField(name).apply { isAccessible = true }.get(null) as T

  companion object { const val SELF = "kitchen-id" }
}
