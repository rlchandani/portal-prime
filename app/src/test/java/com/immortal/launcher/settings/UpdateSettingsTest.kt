/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.settings

import com.immortal.launcher.FleetConfigValues
import com.immortal.launcher.OtaWaitConfig
import com.immortal.launcher.PrefsPortal
import com.immortal.launcher.SettingsPageIds
import com.immortal.launcher.settingsControlHome
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateSettingsTest {
  private val domain = UpdateSettings.domain
  private val spec = domain.specs.single() as EnumSpec<*>
  private val context = PrefsPortal().context

  private fun apply(value: Any) = domain.apply(context, JSONObject().put("waitDays", value))
  private fun days() = OtaWaitConfig.load(context).days

  @Test fun noWaitUntilSomeoneChoosesOne() {
    assertEquals(0, days())
    assertEquals(OtaWaitConfig.Settings(), domain.defaults!!())
    assertEquals(listOf("0" to "No wait", "1" to "1 day", "3" to "3 days", "7" to "7 days"), spec.options)
  }

  @Test fun onlyTheOfferedDaysAreTaken() {
    listOf(7, 3, 1, 0).forEach {
      assertEquals(setOf("waitDays"), apply(it.toString()))
      assertEquals(it, days())
    }
    apply("3")
    listOf("2", "-1", "3.0", " 3", "", "never").forEach { assertTrue(it, apply(it).isEmpty()) }
    assertEquals(3, days())
  }

  @Test fun anUnknownStoredNumberIsNoWait() {
    context.getSharedPreferences("hearthpane_update_wait", 0).edit().putInt("days", 400).apply()
    assertEquals(0, days())
  }

  @Test fun itStaysOnThisPortal() {
    assertEquals(SettingScope.DEVICE, spec.scope)
    assertEquals("${domain.id}.${spec.key}", OtaWaitConfig.FLEET_KEY)
    assertTrue(OtaWaitConfig.FLEET_KEY in SettingsSyncCatalog.NEVER_SYNC)
    assertFalse(OtaWaitConfig.FLEET_KEY in SettingsSyncCatalog.household.keys)
  }

  @Test fun itsRowIsBesideTheUpdateCardAndExplainsItself() {
    assertEquals(SettingsPageIds.ABOUT, settingsControlHome(OtaWaitConfig.FLEET_KEY))
    assertEquals(settingsControlHome("about.version"), settingsControlHome(OtaWaitConfig.FLEET_KEY))
    assertEquals(spec.help, SettingsPresentation.conciseHelp(domain.id, spec.key, spec.help))
  }

  @Test fun theFleetReadsAndWritesTheSameValue() {
    assertEquals("0", FleetConfigValues.values(context)[OtaWaitConfig.FLEET_KEY])
    FleetConfigValues.set(context, OtaWaitConfig.FLEET_KEY, "3")
    assertEquals(3, days())
    apply("7")
    assertEquals("7", FleetConfigValues.values(context)[OtaWaitConfig.FLEET_KEY])
    FleetConfigValues.set(context, "wall", "north")
    assertEquals("north", FleetConfigValues.values(context)["wall"])
    assertNull(OtaWaitConfig.parse("north"))
  }
}
