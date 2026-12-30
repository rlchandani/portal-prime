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

/** A screen only this app can open, that nothing in it opens, is dead weight; its feature lives on elsewhere or not at all. */
class InternalActivitiesTest {
  private val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

  @Test fun `every internal screen is opened from somewhere`() {
    val internal = Regex("""<activity\s.*?(?:/>|</activity>)""", RegexOption.DOT_MATCHES_ALL)
        .findAll(File(main, "AndroidManifest.xml").readText()).map { it.value }
        .filter { "android:exported=\"false\"" in it && "<intent-filter" !in it }
        .mapNotNull { NAME.find(it)?.groupValues?.get(1)?.substringAfterLast('.') }.toList()
    assertTrue(internal.size > 10)
    val opened = File(main, "java").walkTopDown().filter { it.extension == "kt" }
        .flatMap { file -> CLASS.findAll(file.readText()).map { it.groupValues[1] } }.toSet()
    assertEquals(emptyList<String>(), internal.filterNot { it in opened })
  }

  private companion object {
    val NAME = Regex("""android:name="([^"]+)"""")
    val CLASS = Regex("""\b(\w+)::class""")
  }
}
