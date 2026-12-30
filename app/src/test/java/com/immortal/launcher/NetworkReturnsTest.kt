/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.net.Network
import android.net.NetworkCapabilities
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito

class NetworkReturnsTest {
  private val network = Mockito.mock(Network::class.java)
  private val told = mutableListOf<Boolean>()
  private val callback = NetworkReturnsCallback { told.add(it) }

  private fun capabilities(validated: Boolean) = Mockito.mock(NetworkCapabilities::class.java).also {
    Mockito.`when`(it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)).thenReturn(validated)
  }

  /** How often [event] ends a long wait. */
  private fun counted(event: () -> Unit): Int {
    val before = NetworkReturns.count.value
    event()
    return NetworkReturns.count.value - before
  }

  @Test fun aNetworkThatComesUpCountsAndOneThatGoesDoesNot() {
    assertEquals(1, counted { callback.onAvailable(network) })
    assertEquals(0, counted { callback.onLost(network) })
    assertEquals(listOf(true, false), told)
  }

  @Test fun theInternetComingBackBehindTheSameWifiCountsOnce() {
    callback.onAvailable(network)
    callback.onCapabilitiesChanged(network, capabilities(validated = true))
    assertEquals("still fine", 0, counted { repeat(3) { callback.onCapabilitiesChanged(network, capabilities(validated = true)) } })
    assertEquals("lost", 0, counted { repeat(3) { callback.onCapabilitiesChanged(network, capabilities(validated = false)) } })
    assertEquals("back", 1, counted { repeat(3) { callback.onCapabilitiesChanged(network, capabilities(validated = true)) } })
    assertEquals("the household list hears only of the network itself", listOf(true), told)
  }
}
