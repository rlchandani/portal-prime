/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What lies over the picture screen without taking its focus. */
class RoomLookCoverTest {
  @Test fun anyOneCardCoversTheScreen() {
    val up = mutableSetOf<String>()
    val names = RoomLookCover.household.cards.keys
    val cover = RoomLookCover(names.associateWith { name -> { name in up } })
    assertFalse(cover.showing())
    names.forEach { up += it; assertTrue(it, cover.showing()); up -= it }
    assertFalse(cover.showing())
  }

  @Test fun aCardThatCannotTellCounts() =
      assertTrue(RoomLookCover(mapOf("quiet" to { false }, "broken" to { error("no screen") })).showing())

  /** A new overlay has to be decided on: does it cover the room's view of the countdown? */
  @Test fun everyOverlayIsCountedOrKnownToBeSmall() {
    val sources = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher")).first { it.isDirectory }
    val small = setOf("BarWatchService", "IntercomOnAirOverlay", "OverlayHold", "PinnedAppFrameHost", "QuickBar", "RemoteCursor", "RoomLookCover")
    val overlays = sources.walkTopDown().filter { it.extension == "kt" && "TYPE_ACCESSIBILITY_OVERLAY" in it.readText() }
        .map { it.nameWithoutExtension }.toSet() - small
    val cover = File(sources, "RoomLookCover.kt").readText()
    val counted = Regex("\\{ (\\w+)\\.(showing|onScreen) \\}").findAll(cover).map { it.groupValues[1] }.toSet()
    assertEquals(overlays, counted)
  }

  /** The one answer that leaves this feature: yes or no, for the lamp's timer alone. */
  @Test fun onlyTheLampAsksAndHearsYesOrNo() {
    val sources = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher")).first { it.isDirectory }
    val naming = sources.walkTopDown().filter { it.extension == "kt" && "householdCardShowing" in it.readText() }.map { it.name }.toSet()
    assertEquals(setOf("RoomLookCover.kt", "LampActivity.kt"), naming)
    val line = File(sources, "RoomLookCover.kt").readLines().single { "fun householdCardShowing" in it }
    assertEquals("internal fun householdCardShowing(): Boolean = RoomLookCover.household.showing()", line)
  }
}
