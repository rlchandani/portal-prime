/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.settings

import com.immortal.launcher.CallingConfig
import com.immortal.launcher.ControlCenterConfig
import com.immortal.launcher.DinnerConfig
import com.immortal.launcher.DoorbellConfig
import com.immortal.launcher.PrefsPortal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Switches that say "this Portal" used to change every Portal. They keep the value they had, and no peer moves them. */
class ThisPortalSwitchesTest {
  private val catalog = SettingsSyncCatalog.household
  private val switches = listOf("calling.messagesOn", "calling.phonesOn", "dinner.receive", "doorbell.listen",
      "controlcenter.bannersListen")

  private fun values(portal: PrefsPortal) = with(portal.context) {
    listOf(CallingConfig.load(this).messagesOn, CallingConfig.load(this).phonesOn, DinnerConfig.load(this).receive,
        DoorbellConfig.load(this).listen, ControlCenterConfig.load(this).bannersListen)
  }

  @Test fun anOlderPortalsValuesNeverLandInEitherDirection() = listOf(true, false).forEach { mine ->
    val portal = PrefsPortal()
    CallingConfig.setMessagesOn(portal.context, mine)
    CallingConfig.setPhonesOn(portal.context, mine)
    CallingConfig.setWhoCanCall(portal.context, if (mine) "home" else "nobody")
    DinnerConfig.setReceive(portal.context, mine)
    DoorbellConfig.setListen(portal.context, mine)
    ControlCenterConfig.setBannersListen(portal.context, mine)
    val who = CallingConfig.load(portal.context).whoCanCall

    assertEquals(emptySet<String>(), catalog.apply(portal.context,
        switches.associateWith { !mine } + ("calling.whoCanCall" to if (mine) "nobody" else "home")))
    assertEquals("kept as they were", switches.map { mine }, values(portal))
    assertEquals(who, CallingConfig.load(portal.context).whoCanCall)
  }

  @Test fun noneOfThemIsSentToAnotherPortal() {
    val sent = catalog.read(PrefsPortal().context).keys
    (switches + "calling.whoCanCall").forEach {
      assertFalse(it, it in sent)
      assertNull(it, catalog.wellFormed(it, true))
    }
  }
}
