/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class CountdownTextTest {
  @Test fun aYearlyDateIsReadInWords() {
    assertEquals("4 March · every year", CountdownText.date(3, 4, 0, Locale.UK))
    assertEquals("29 February · every year", CountdownText.date(2, 29, 0, Locale.UK))
  }

  @Test fun aOneOffDateAlsoNamesItsYear() {
    assertEquals("31 December 2027 · once", CountdownText.date(12, 31, 2027, Locale.UK))
  }

  @Test fun theMonthIsInTheHouseholdsLanguage() {
    assertEquals("4 mars · every year", CountdownText.date(3, 4, 0, Locale.FRANCE))
  }

  @Test fun anImpossibleSavedDateIsShownAsSavedAndNeverCrashes() {
    assertEquals("31 April 2026 · once", CountdownText.date(4, 31, 2026, Locale.UK))
    listOf(0 to 1, 13 to 1, 15 to -2, 3 to 0, 3 to 32, Int.MIN_VALUE to 1, Int.MAX_VALUE to 1).forEach { (month, day) ->
      assertEquals("$month/$day", "Unknown date", CountdownText.date(month, day, 0, Locale.UK))
    }
  }

  @Test fun aNegativeSavedYearReadsAsYearly() {
    assertEquals("4 March · every year", CountdownText.date(3, 4, -10, Locale.UK))
  }
}
