/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** On the Stocks page "Options" would read as stock options. */
class StocksFormTitleTest {
  private fun source(name: String): String =
      listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
          .first { it.isDirectory }.resolve(name).readText()

  @Test fun theFormIsCalledWhatItDoes() {
    assertTrue("""ApprovedEditorsForm("Add a stock", actions = {""" in source("StocksSettingsActivity.kt"))
    assertTrue("SectionLabel(title)" in source("ApprovedEditorsUi.kt").substringAfter("fun ApprovedEditorsForm("))
  }
}
