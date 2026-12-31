/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicQueueRoomTest {
  @Test fun sidewaysOnTheSmallPortalARowEndsBeforeTheJarvisButton() {
    val screen = 1280f
    val rowEnd = screen - MusicStageGeometry.COMPACT.pad - MusicQueueRoom.besideJarvis(LayoutClass.COMPACT_LANDSCAPE)
    assertTrue("$rowEnd", rowEnd < screen - JarvisOrbView.TAP_REACH_DP)
    assertEquals("the button's middle is 64 dp from the edge, it takes touches 48 dp around it", 112f, JarvisOrbView.TAP_REACH_DP, 0.5f)
  }

  @Test fun elsewhereTheRowsKeepTheirWidth() {
    (LayoutClass.entries - LayoutClass.COMPACT_LANDSCAPE).forEach {
      assertEquals(it.name, 0f, MusicQueueRoom.besideJarvis(it), 0f)
    }
  }

  @Test fun upNextLeavesThatRoom() {
    assertTrue(".padding(end = beside), state = listState" in pane())
  }

  private fun pane(): String {
    val path = "src/main/java/com/immortal/launcher/MusicV3QueuePane.kt"
    return listOf(File(path), File("app/$path")).first { it.isFile }.readText()
  }

  /** Nothing in the pane may lie over the list: the message is the list's neighbour in a column. */
  @Test fun removedStandsUnderTheListAndNotOverIt() {
    val body = pane().substringAfter("internal fun MusicV3QueuePane(").substringBefore("\n}\n")
    val column = body.substringAfter("  Column(")
    assertTrue("Modifier.weight(1f)" in column.substringBefore("{ QueueList("))
    assertTrue("RemovedToast(" in column.substringAfter("{ QueueList("))
    assertTrue("nothing is aligned over it", ".align(" !in body)
  }
}
