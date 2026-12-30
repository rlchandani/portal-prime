/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log

/**
 * Entry point for the shared household list. Call [install] once from `ImmortalApp.onCreate`,
 * after `RemoteFeatureRoutes.registerHouseholdKey()` and `HouseholdBus.start(...)`.
 *
 * Registers `/remote/list` (phone), the `list_rev` bus signal, a default-network callback for
 * offline catch-up of everything the household shares ([HouseholdReturns]; no polling), migrates the old To-do list once, and announces
 * this Portal's list so peers that changed while it was off can exchange with it. The saved list is
 * read, migrated and announced, in that order, off the main thread ([StartupLoad]).
 */
internal object HouseholdListFeature {
  private const val TAG = "ImmortalHouseholdList"
  @Volatile private var installed = false

  fun install(context: Context) {
    if (installed) return
    installed = true
    val app = context.applicationContext
    ClockJumpAnnounce.start()
    HouseholdListSync.attach(app)
    HouseholdListStore.setListener { ctx, before, after, source -> HouseholdListSync.onLocalChange(ctx, before, after, source) }
    RemoteFeatureRoutes.register(HouseholdListRoute.PATH) { ctx, method, body -> HouseholdListRoute.handle(ctx, method, body) }
    HouseholdBus.register(HouseholdListPeerAuth.SIGNAL_TYPE) { ctx, message -> HouseholdListSync.onSignal(ctx, message) }
    StartupLoad().run("HouseholdList", load = {
      HouseholdListStore.ensureLoaded(app)
      HouseholdListStore.migrateTodosOnce(app)
      HouseholdListStore.migrateLateTodosOnce(app)
    }, after = {
      watchNetwork(app)
      HouseholdListSync.signal(app)
    })
  }

  /** Everything shared, the list too: what a Portal says at its start. */
  fun announce(context: Context) {
    HouseholdListSync.signal(context)
    others(context).forEach { it() }
  }

  private fun others(context: Context): List<() -> Unit> = listOf(
      { ReminderSync.signal(context) }, { ChoreSync.signal(context) }, { SharedTimers.onReturn(context) })

  private fun watchNetwork(context: Context) {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
    val returns = HouseholdReturns(list = { HouseholdListSync.onNetwork(context, it) }, others = others(context))
    runCatching {
      // Started before the Wi-Fi (after a power cut): Android says nothing until there is one, and that is a return.
      if (cm.activeNetwork == null) returns.onNetwork(false)
      cm.registerDefaultNetworkCallback(NetworkReturnsCallback(returns::onNetwork))
    }.onFailure { Log.w(TAG, "network callback unavailable; offline catch-up relies on the next change", it) }
  }
}

/**
 * What the household shares catches up when the network is back: [list] says whether this is a return, and then each of
 * [others] asks once. Without this they waited for the next change or restart. Each works on its own thread.
 */
internal class HouseholdReturns(private val list: (available: Boolean) -> Boolean, private val others: List<() -> Unit>) {
  fun onNetwork(available: Boolean) {
    if (list(available)) others.forEach { it() }
  }
}
