/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.mutableStateOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The answer to Control Center's question when the covers it is about change meanwhile ([CcUi.confirmed]). */
class CcUiConfirmTest {
  private fun entity(id: String, name: String, vararg members: String) = CcEntity(id, "closed",
      mapOf("friendly_name" to name) + if (members.isEmpty()) emptyMap() else mapOf("entity_id" to members.toList()))
  private fun house(vararg covers: String) = CcUiState(entities = (covers.map { entity(it, it.substringAfter('.')) } +
      entity("cover.all", "All covers", *covers) + entity("scene.x", "Quiet", *covers)).associateBy { it.id })

  private inner class Screen {
    var drawn = house("cover.porch")
    var now = 10_000L
    val sent = ArrayList<CcCall>()
    val ui = CcUi(PrefsPortal().context, mutableStateOf(CcNav()), { drawn }, { now }, { call, _ -> sent += call; true })
    val group get() = drawn.entity("cover.all")!!
    val open get() = CcCalls.coverOpen(group)
    fun yes() = ui.confirmed(open, (ui.openModal as CcModal.Garage).asked)
  }

  @Test fun `asked again, a double tap doesn't answer it`() {
    val s = Screen()
    s.ui.act(s.group, s.open)
    assertFalse(s.ui.openModal!!.again)
    listOf(house("cover.porch", "cover.side"), house("cover.porch", "cover.side", "cover.back")).forEach { next ->
      s.drawn = next
      s.yes()
      val again = s.ui.openModal as CcModal.Garage
      assertTrue(again.again)
      assertEquals(CcUnclear.asked(s.group, next.sceneMembers), again.asked)
      s.now += 5_000 // a slow drawing
      s.yes()
      s.ui.askedAgainShown(again)
      s.now += HaDashboardGate.DOUBLE_TAP_MS - 1
      s.ui.askedAgainShown(again)
      s.yes()
      assertEquals(again, s.ui.openModal)
      assertEquals(emptyList<CcCall>(), s.sent)
      s.now += 1
    }
    s.yes()
    assertEquals(listOf(s.open), s.sent)
    assertNull(s.ui.openModal)
  }

  @Test fun `a scene asked again waits too, the first question doesn't`() {
    val s = Screen()
    val run = { CcCalls.run(s.drawn.entity("scene.x")!!) }
    fun held() = s.ui.askedAnew(s.drawn.entity("scene.x"), run(), (s.ui.openModal as CcModal.ScenePreview).asked)
    s.ui.act(s.drawn.entity("scene.x")!!, run())
    assertFalse(held())
    s.drawn = house("cover.side")
    assertTrue(held())
    assertTrue(s.ui.openModal!!.again)
    assertTrue("not read yet", held())
    s.ui.askedAgainShown(s.ui.openModal!!)
    s.now += HaDashboardGate.DOUBLE_TAP_MS
    assertFalse(held())
  }
}
