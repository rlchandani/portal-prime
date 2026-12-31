/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** How often this Portal got a network, or its internet back, since the app started: a reader that is waiting to try again need not wait longer. */
internal object NetworkReturns {
  private val state = MutableStateFlow(0)
  val count: StateFlow<Int> = state.asStateFlow()

  private val listeners = CopyOnWriteArrayList<() -> Unit>()

  fun note() {
    state.update { it + 1 }
    listeners.forEach { it() }
  }

  /** For a reader without a coroutine: [onReturn] runs on any thread, until the answered function is called. */
  fun listen(onReturn: () -> Unit): () -> Unit {
    listeners.add(onReturn)
    return { listeners.remove(onReturn) }
  }
}

/**
 * Counts [NetworkReturns] on the default network and passes on whether there is one. Wi-Fi can stay up while the internet
 * behind it fails: then only Android's own check ("validated") tells that it is back. Capabilities change all the time
 * (signal strength), so only that step counts.
 */
internal class NetworkReturnsCallback(private val onNetwork: (available: Boolean) -> Unit) : ConnectivityManager.NetworkCallback() {
  private var validated = false

  override fun onAvailable(network: Network) {
    NetworkReturns.note()
    onNetwork(true)
  }

  override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
    val before = validated
    validated = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    if (validated && !before) NetworkReturns.note()
  }

  override fun onLost(network: Network) {
    validated = false
    onNetwork(false)
  }
}
