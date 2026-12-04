package com.immortal.launcher

import com.immortal.launcher.ToolsLibraryRows.Block
import org.junit.Assert.assertEquals
import org.junit.Test

class ToolsLibraryRowsTest {
  private fun g(name: String, n: Int) = name to List(n) { "$name$it" }

  @Test fun smallNeighbouringGroupsShareARowAndFullGroupsKeepTheirOwn() {
    val blocks = ToolsLibraryRows.pack(listOf(g("Everyday", 7), g("Home", 4), g("Discover", 2), g("Advanced", 1)), 4)
    assertEquals(listOf("Group:Everyday", "Group:Home", "Shared:Discover+Advanced"), blocks.map(::label))
  }

  @Test fun groupsThatTogetherOverflowARowDoNotShare() {
    val blocks = ToolsLibraryRows.pack(listOf(g("A", 3), g("B", 2)), 4)
    assertEquals(listOf("Group:A", "Group:B"), blocks.map(::label))
  }

  @Test fun aSingleColumnNeverShares_andEmptyGroupsVanish() {
    assertEquals(listOf("Group:A", "Group:B"), ToolsLibraryRows.pack(listOf(g("A", 1), g("B", 1)), 1).map(::label))
    assertEquals(listOf("Group:A"), ToolsLibraryRows.pack(listOf(g("A", 2), g("Empty", 0)), 4).map(::label))
  }

  @Test fun withoutAdvancedDiscoverStandsAlone() {
    assertEquals(listOf("Group:Everyday", "Group:Home", "Group:Discover"),
        ToolsLibraryRows.pack(listOf(g("Everyday", 7), g("Home", 4), g("Discover", 2)), 4).map(::label))
  }

  private fun label(b: Block<String>): String = when (b) {
    is Block.Group -> "Group:${b.section}"
    is Block.Shared -> "Shared:" + b.groups.joinToString("+") { it.first }
  }
}
