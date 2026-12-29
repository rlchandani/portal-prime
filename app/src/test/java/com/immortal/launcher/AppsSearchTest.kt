/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What stays in the search of the retained Apps page, and for whom. */
class AppsSearchTest {
  private val family = AppsAudience(WhosThereHomeView(), guests = false)
  private val guests = family.copy(guests = true)
  private val alex = family.copy(home = WhosThereHomeView(personal = true, names = listOf("Alex")))

  private fun search(open: Boolean = false, waiting: String? = null) = AppsSearch(family, open, waiting)

  private fun assertUnfiltered(search: AppsSearch) {
    assertEquals("", search.query)
    assertFalse(search.open)
  }

  @Test fun leavingAndReturningFindsAppsUnfilteredAgain() {
    val search = search().apply { hand("photo") }
    assertEquals("photo", search.query)
    assertTrue(search.open)
    search.leave()
    assertUnfiltered(search)
  }

  @Test fun aHandedOverWordEditedInAppsGoesOnLeavingToo() =
      assertUnfiltered(search().apply { hand("photo"); type("photos"); leave() })

  @Test fun aWordTypedInAppsStaysOnLeaving() {
    val search = search().apply { show(); type("clock"); leave() }
    assertEquals("clock", search.query)
    assertTrue(search.open)
  }

  @Test fun closingAHandedOverSearchMakesTheNextWordTheirOwn() =
      assertEquals("clock", search().apply { hand("photo"); toggle(); toggle(); type("clock"); leave() }.query)

  @Test fun guestModeAndAnotherAudienceClearAHandedOverWord() = listOf(guests, alex).forEach { next ->
    assertUnfiltered(search().apply { hand("photo"); showFor(next) })
  }

  @Test fun guestModeAndAnotherAudienceClearATypedWordButKeepTheFieldOpen() = listOf(guests, alex).forEach { next ->
    val search = search().apply { show(); type("clock"); showFor(next) }
    assertEquals("", search.query)
    assertTrue(search.open)
  }

  @Test fun theSameAudienceKeepsTheWord() =
      assertEquals("clock", search().apply { show(); type("clock"); showFor(family.copy()) }.query)

  @Test fun anEmptyWordClearsAnOldFilter() {
    assertUnfiltered(search().apply { show(); type("clock"); hand("") })
    assertUnfiltered(search().apply { hand("photo"); hand("") })
  }

  @Test fun aPageComposedForAWordStartsFiltered() {
    val search = search(waiting = "photo")
    assertEquals("photo", search.query)
    assertTrue(search.open)
    assertUnfiltered(search.apply { leave() })
    assertUnfiltered(search(waiting = ""))
    assertUnfiltered(search(waiting = null))
  }
}
