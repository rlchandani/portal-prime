/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.settings

import com.immortal.launcher.AlarmSkipConfig
import com.immortal.launcher.FeatureRegistry
import com.immortal.launcher.FeatureStage
import com.immortal.launcher.PrefsPortal
import com.immortal.launcher.SettingsPageIds
import com.immortal.launcher.settingsControlHome
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmSkipSettingsTest {
  private val portal = PrefsPortal()

  @Test fun skippingIsOffUntilSomebodyTurnsItOn() {
    assertFalse(AlarmSkipConfig.load(portal.context).enabled)
    assertEquals(setOf("enabled"), AlarmSkipSettings.domain.apply(portal.context, JSONObject().put("enabled", true)))
    assertTrue(AlarmSkipConfig.load(portal.context).enabled)
  }

  @Test fun itSaysItIsExperimentalAndStaysOnThisPortal() {
    val spec = AlarmSkipSettings.domain.specs.single() as BoolSpec<*>
    assertSame(FeatureRegistry.SKIP_NEXT_RING, spec.feature)
    assertEquals(FeatureStage.EXPERIMENTAL, FeatureRegistry.SKIP_NEXT_RING.stage)
    assertFalse(spec.effectiveScope.synced)
  }

  @Test fun itIsOnTheAlarmsPage() = assertEquals(SettingsPageIds.ALARMS, settingsControlHome("alarmskip.enabled"))
}
