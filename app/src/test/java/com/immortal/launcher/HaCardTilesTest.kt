/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which entities the Home Assistant card shows and asks for, and what it says about the others. */
class HaCardTilesTest {
  private fun entities(count: Int): List<HaConfig.Entity> =
      (1..count).map { HaConfig.Entity("light.example_$it", "Lamp $it") }

  @Test
  fun `two tiles a row, as many rows as the card is high, the rest is counted`() {
    // Tiles to (shown, left out) for one to four rows.
    val expected = mapOf(
        0 to listOf(0 to 0, 0 to 0, 0 to 0, 0 to 0),
        2 to listOf(2 to 0, 2 to 0, 2 to 0, 2 to 0),
        3 to listOf(2 to 1, 3 to 0, 3 to 0, 3 to 0),
        9 to listOf(2 to 7, 4 to 5, 6 to 3, 8 to 1),
    )
    for ((count, byRows) in expected) byRows.forEachIndexed { index, want ->
      val card = HaCardTiles.of(entities(count), index + 1)
      assertEquals("$count tiles, ${index + 1} rows", want, card.ids.size to card.more)
    }
  }

  @Test
  fun `the first ones are shown in their order, an odd one alone in its row`() {
    val card = HaCardTiles.of(entities(5), 3)
    assertEquals(listOf(listOf("Lamp 1", "Lamp 2"), listOf("Lamp 3", "Lamp 4"), listOf("Lamp 5")),
        card.rows.map { row -> row.map { it.name } })
    assertEquals((1..5).map { "light.example_$it" }, card.ids)
  }

  @Test
  fun `the line names the number and is missing when all are shown`() {
    assertEquals("7 more", HaCardTiles.of(entities(9), 1).moreLine)
    assertEquals("1 more", HaCardTiles.of(entities(3), 1).moreLine)
    assertNull(HaCardTiles.of(entities(2), 1).moreLine)
    assertNull(HaCardTiles.of(entities(0), 1).moreLine)
  }
}
