/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

class MqttStatusTest {
  @Test fun withoutABrokerThePageAsksForOne() {
    for (old in listOf("", "Off", "Connected to old-broker"))
      assertEquals("Enter your broker's address and tap Apply.", MqttStatus.line(" ", old))
  }

  @Test fun aRefusedLoginIsNotAnUnreachableBroker() {
    assertEquals("Can't reach broker at broker", MqttStatus.failure("broker", null))
    for (code in listOf(4, 5)) assertEquals("broker refused the username or password", MqttStatus.failure("broker", code))
    assertEquals("broker refused the connection", MqttStatus.failure("broker", 3))
  }

  @Test fun withABrokerThePageShowsTheConnection() {
    assertEquals("Starting…", MqttStatus.line("broker", ""))
    assertEquals("Connected to broker", MqttStatus.line("broker", "Connected to broker"))
  }
}
