/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Done" in the item window while a new name is being typed. */
class HouseholdListRenameDoneTest {
  @Test fun aChangedNameIsSavedTidy() {
    assertEquals("Oat milk", renameOnDone("Milk", "Oat milk"))
    assertEquals("Oat milk", renameOnDone("Milk", "  Oat   milk "))
    assertEquals("only the capitals changed", "milk", renameOnDone("Milk", "milk"))
  }

  @Test fun theSameNameIsNotWritten() {
    assertNull(renameOnDone("Milk", "Milk"))
    assertNull(renameOnDone("Milk", " Milk "))
  }

  @Test fun anEmptyNameIsNotWritten() {
    assertNull(renameOnDone("Milk", ""))
    assertNull(renameOnDone("Milk", "   "))
  }

  @Test fun withoutRenamingThereIsNothingToSave() {
    assertNull(renameOnDone(null, null))
    assertNull("after Cancel or Save", renameOnDone("Milk", null))
  }

  /** The window can't be drawn here; this pins that its "Done" asks [renameOnDone] and then closes. */
  @Test fun doneUsesIt() {
    val path = "src/main/java/com/immortal/launcher/HouseholdListDialogs.kt"
    val done = listOf(File(path), File("app/$path")).first { it.isFile }.readText()
        .substringAfter("ApprovedHomePillButton(\"Done\")").substringBefore("\n    }\n")
    assertTrue("renameOnDone(" in done.substringBefore("onDismiss()"))
    assertTrue("onDismiss()" in done)
  }
}
