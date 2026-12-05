/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Plan models arriving (Control Center became visible) must publish; a reused cache instance must not. */
class CcUiStatePlanModelsEqualityTest {
  private val floor = CcFloor("g", "Ground", listOf(CcRoom("kitchen", "Kitchen", CcRect(0, 0, 10, 8))))
  private val model = CcPlanModel.build(floor, emptyMap(), ControlCenterConfig.Settings(), 0L, emptyMap())
  private val base = CcUiState(now = 60_000L)

  @Test fun planModelsArrivingIsAChange() {
    assertNotEquals(base, base.copy(planModels = mapOf("g" to model)))
  }

  @Test fun theSameModelInstancesCompareEqual() {
    val a = base.copy(planModels = mapOf("g" to model))
    assertEquals(a, a.copy(planModels = LinkedHashMap(mapOf("g" to model))))
  }

  @Test fun aRebuiltModelIsAChange() {
    val rebuilt = CcPlanModel.build(floor.copy(name = "Main"), emptyMap(), ControlCenterConfig.Settings(), 0L, emptyMap())
    assertNotEquals(base.copy(planModels = mapOf("g" to model)), base.copy(planModels = mapOf("g" to rebuilt)))
  }
}
