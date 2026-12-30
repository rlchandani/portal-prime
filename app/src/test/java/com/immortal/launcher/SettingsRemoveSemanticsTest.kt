/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a screen reader gets from the Remove buttons of Settings (cameras, tiles, alarms and the rest). */
class SettingsRemoveSemanticsTest {
  /** As Compose collects one element: from the inside out, a clearing modifier dropping all that is inside it. */
  private fun semantics(modifier: Modifier): SemanticsConfiguration {
    val nodes = modifier.foldIn(emptyList<Modifier.Node>()) { all, element ->
      if (element is ModifierNodeElement<*>) all + element.create() else all
    }.filterIsInstance<SemanticsModifierNode>()
    var config = SemanticsConfiguration()
    for (node in nodes.reversed()) {
      if (node.shouldClearDescendantSemantics) config = SemanticsConfiguration()
      with(node) { config.applySemantics() }
    }
    return config
  }

  private fun button(spoken: String, enabled: Boolean = true, onClick: (() -> Unit)?): SemanticsConfiguration {
    var made: Modifier = Modifier
    HomeComposition().run({
      made = settingsRemoveAction("Remove", spoken, RoundedCornerShape(16.dp), Color.White, enabled, onClick)
    }) { settle -> settle() }
    return semantics(made)
  }

  @Test fun aButtonNamedAfterItsRowCanBePressed() {
    var pressed = 0
    val said = button("Remove Garden") { pressed++ }
    val press = said.getOrNull(SemanticsActions.OnClick)
    assertNotNull("a screen reader must be able to press it", press)
    assertTrue(press!!.action!!.invoke())
    assertEquals(1, pressed)
    assertEquals(Role.Button, said.getOrNull(SemanticsProperties.Role))
    assertEquals(listOf("Remove Garden"), said.getOrNull(SemanticsProperties.ContentDescription))
  }

  @Test fun aPlainRemoveCanBePressedAndKeepsItsVisibleName() {
    val said = button("Remove") {}
    assertNotNull(said.getOrNull(SemanticsActions.OnClick))
    assertNull(said.getOrNull(SemanticsProperties.ContentDescription))
  }

  @Test fun aDisabledOneSaysSoWithItsName() {
    val said = button("Remove Garden", enabled = false) {}
    assertNull(said.getOrNull(SemanticsActions.OnClick))
    assertNotNull(said.getOrNull(SemanticsProperties.Disabled))
    assertEquals(listOf("Remove Garden"), said.getOrNull(SemanticsProperties.ContentDescription))
  }

  @Test fun insideARowThatTakesThePressItHasNone() =
      assertNull(button("Remove", onClick = null).getOrNull(SemanticsActions.OnClick))
}
