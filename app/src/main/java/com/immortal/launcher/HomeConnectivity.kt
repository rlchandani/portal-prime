/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Connected / Offline / null (not checked yet), polled every [HomeConnectivity.RECHECK_MS] only while
 * the launcher is started (it used to poll forever, even stopped) and re-checked at once on return.
 * The header shows it on every tab. Equal results are no-op writes.
 */
@Composable
internal fun rememberHomeConnected(): State<Boolean?> {
  val context = LocalContext.current
  val owner = LocalLifecycleOwner.current
  val connected: MutableState<Boolean?> = remember { mutableStateOf(null) }
  LaunchedEffect(owner) {
    owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      while (true) {
        connected.value = HomeConnectivity.isConnected(context)
        delay(HomeConnectivity.RECHECK_MS)
      }
    }
  }
  return connected
}

/**
 * Home's header "Connected" check. `activeNetwork` is a binder call into system_server (1-6 ms on
 * Family per resume, more under contention), so it runs on [io], never the main thread.
 */
internal object HomeConnectivity {
  /** Interval between re-checks while Home is composed. */
  const val RECHECK_MS = 15_000L

  suspend fun isConnected(
      context: Context,
      io: CoroutineDispatcher = Dispatchers.IO,
      probe: (Context) -> Boolean = ::hasActiveNetwork,
  ): Boolean = withContext(io) { runCatching { probe(context) }.getOrDefault(false) }

  private fun hasActiveNetwork(context: Context): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val network = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(network) ?: return false
    return reachesInternet(network = true,
        internet = caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET),
        validated = caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED))
  }

  /**
   * Connected means the internet answers, not just that Wi-Fi is up (found 2026-12-05: with the router up and the
   * ISP down Home said Connected and the offline banner never showed). VALIDATED is Android's own internet check;
   * the household Portals report it (Family Wi-Fi: INTERNET&…&VALIDATED). Pure.
   */
  fun reachesInternet(network: Boolean, internet: Boolean, validated: Boolean): Boolean = network && internet && validated
}
