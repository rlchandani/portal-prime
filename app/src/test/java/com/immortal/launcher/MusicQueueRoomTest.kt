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

  @Test fun atTheTopTheListMovesByWhatTheMessageTakes() {
    assertEquals(100, MusicQueueRoom.moveForMessage(before = 352, now = 252, atTop = true))
    assertEquals("scrolled by hand", 0, MusicQueueRoom.moveForMessage(before = 352, now = 252, atTop = false))
    assertEquals("the message is gone", 0, MusicQueueRoom.moveForMessage(before = 252, now = 352, atTop = true))
    assertEquals("first drawn", 0, MusicQueueRoom.moveForMessage(before = 0, now = 352, atTop = true))
    assertEquals("not in sight", 0, MusicQueueRoom.moveForMessage(before = 352, now = 0, atTop = true))
  }

  /** What these do is in [MusicQueueMessageRoomTest]; here, that the page uses them. */
  @Test fun thePageKeepsTheMessagesSpaceAndItsListFollows() {
    fun body(name: String) = pane().substringAfter("fun $name(").substringBefore("\n}\n")
    val page = body("MusicV3QueuePane")
    assertTrue("{ room.kept.toDp() }" in page)
    assertTrue("heightIn(min = kept).onSizeChanged { room.sized(it.height) }" in page)
    val list = body("QueueList")
    assertTrue(list.substringAfter("  if (undo) {\n").substringBefore("\n  }\n").let {
      "FollowQueueMessage(room, remember(listState) { LazyQueueListPlace(listState) }," in it &&
          "keepNext = layout.compact && !layout.compactPortrait" in it
    })
    val followed = File(pageFile().parentFile, "MusicQueueMessageRoom.kt").readText()
    assertTrue("every scroll, not only a finger's", "override val scrolling: Boolean get() = list.isScrollInProgress" in followed)
    val toast = body("RemovedToast")
    assertTrue("room.messageUp()" in toast && "onDispose { room.messageGone() }" in toast)
    assertTrue("the list's place is read before the song is back",
        toast.indexOf("room.undone()") in 0 until toast.indexOf("YouTubeMusicEngine.undoRemove("))
  }

  private fun pageFile(): File {
    val path = "src/main/java/com/immortal/launcher/MusicV3QueuePane.kt"
    return listOf(File(path), File("app/$path")).first { it.isFile }
  }

  private fun pane(): String = pageFile().readText()

  /** Nothing in the pane may lie over the list: the message is the list's neighbour in a column. */
  @Test fun removedStandsUnderTheListAndNotOverIt() {
    val body = pane().substringAfter("internal fun MusicV3QueuePane(").substringBefore("\n}\n")
    val column = body.substringAfter("  Column(")
    assertTrue("Modifier.weight(1f)" in column.substringBefore("{ QueueList("))
    assertTrue("RemovedToast(" in column.substringAfter("{ QueueList("))
    assertTrue("nothing is aligned over it", ".align(" !in body)
  }
}
