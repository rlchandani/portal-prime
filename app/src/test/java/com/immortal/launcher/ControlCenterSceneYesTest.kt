/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.HaDashboardSession.Action
import org.junit.Assert.assertEquals
import org.junit.Test

/** A yes to a scene without a member list, as it is stored: given on one surface, it counts on all of them. */
class ControlCenterSceneYesTest {
  private val c = PrefsPortal().context
  private val hub = CcEntity("scene.hub", "x", mapOf("friendly_name" to "Dinner"))

  private fun ask() = CcPolicy.ask(hub, CcCalls.run(hub), ControlCenterConfig.Settings(), ControlCenterConfig.scenesSeen(c))

  @Test fun aRunFromBeforeTheQuestionIsNoYes() {
    ControlCenterConfig.markSceneSeen(c, hub.id)
    assertEquals(CcPolicy.Ask.CONFIRM, ask())
    assertEquals(emptySet<String>(), ControlCenterConfig.blindScenesApproved(c))
  }

  @Test fun aYesInControlCenterOrOnThePhoneCountsOnTheHomeAssistantPage() {
    ControlCenterConfig.markSceneSeen(c, CcPolicy.sceneYes(hub))
    assertEquals(CcPolicy.Ask.NONE, ask())
    assertEquals(setOf(hub.id), ControlCenterConfig.blindScenesApproved(c))
  }

  @Test fun aYesOnTheHomeAssistantPageCountsInControlCenter() {
    rememberSceneYes(c, Action.Scene(hub.id, "Dinner"))
    assertEquals(CcPolicy.Ask.NONE, ask())
  }

  @Test fun inKidsModeNothingIsRememberedAndThePageStillRefuses() {
    ControlCenterConfig.setPortalMode(c, ControlCenterConfig.MODE_KIDS)
    val action = Action.Scene(hub.id, "Dinner")
    rememberSceneYes(c, action)
    rememberSceneYes(c, Action.Scene("scene.evening", "Evening", List(8) { "light.l$it" }))
    assertEquals(emptySet<String>(), ControlCenterConfig.scenesSeen(c))
    assertEquals(emptySet<String>(), ControlCenterConfig.blindScenesApproved(c))
    val rules = HaDashboardGuard.Rules(ControlCenterConfig.load(c), ControlCenterConfig.scenesSeen(c),
        approved = ControlCenterConfig.blindScenesApproved(c))
    assertEquals(HaDashboardGuard.Verdict.Refuse(HaDashboardGuard.KIDS), HaDashboardGuard.decide(action, haHouse(), rules))
  }

  @Test fun theTwoKindsAreKeptApart() {
    ControlCenterConfig.markSceneSeen(c, CcPolicy.sceneYes(hub))
    ControlCenterConfig.markSceneSeen(c, "scene.evening")
    ControlCenterConfig.markSceneSeen(c, "scene.night")
    assertEquals(setOf(CcPolicy.unlisted(hub.id), "scene.evening", "scene.night"), ControlCenterConfig.scenesSeen(c))
    assertEquals(setOf(hub.id), ControlCenterConfig.blindScenesApproved(c))
  }
}
