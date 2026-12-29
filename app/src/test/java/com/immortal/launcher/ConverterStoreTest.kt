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

/** The converter opens on the last category and units used, whatever was saved. */
class ConverterStoreTest {
  private val portal = PrefsPortal()

  @Test fun theFirstVisitOpensMetresToFeetAndWritesNothing() {
    assertEquals(ConverterChoice("Length", "m", "ft"), ConverterStore.load(portal.context))
    assertEquals(0, portal.prefs(ConverterStore.PREFS).writeCount)
  }

  @Test fun everyCategoryAndUnitComesBackAfterARestart() {
    val categories = Converter.UNIT_CATEGORIES.map { it.first } + Converter.CURRENCY
    for (category in categories) {
      val units = Converter.unitsOf(category)!!
      for (unit in units) {
        val choice = ConverterChoice(category, unit, units.last())
        ConverterStore.save(portal.context, choice)
        assertEquals(choice, ConverterStore.load(portal.context))
      }
    }
  }

  @Test fun aUnitThatNoLongerExistsOpensItsCategorysFirstPair() {
    assertEquals(ConverterChoice("Volume", "L", "mL"), ConverterStore.decode("Volume|pint|mL"))
    assertEquals(ConverterChoice("Volume", "L", "mL"), ConverterStore.decode("Volume|mL|pint"))
    assertEquals(ConverterChoice("Currency", "EUR", "USD"), ConverterStore.decode("Currency|XXX|INR"))
    // A unit of another category is no unit here.
    assertEquals(ConverterChoice("Mass", "kg", "g"), ConverterStore.decode("Mass|kg|ft"))
  }

  @Test fun damagedDataNeverBreaksTheConverter() {
    for (text in listOf(null, "", "|", "||", "Area|m|ft", "length|m|ft", "{}"))
      assertEquals("saved=$text", ConverterChoice.DEFAULT, ConverterStore.decode(text))
    for (text in listOf("Speed", "Speed|mph", "Speed|mph|kn|extra"))
      assertEquals("saved=$text", ConverterChoice("Speed", "km/h", "m/s"), ConverterStore.decode(text))
  }

  @Test fun unknownCategoriesHaveNoUnits() {
    assertNull(Converter.unitsOf("Area"))
    assertNull(ConverterChoice.firstOf("Area"))
  }
}
