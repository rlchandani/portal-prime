/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** One child finishes at the bottom of the cards; the next one's must not open there. */
class RoutineCardScrollTest {
  @Test fun everyChildsCardsOpenAtTheTop() {
    var kid by mutableStateOf("ada")
    var ticks by mutableStateOf(0)
    var scroll: ScrollState? = null
    HomeComposition().run({
      ticks // a tick draws the cards anew
      scroll = rememberCardScroll("morning", kid)
    }) { settle ->
      settle()
      val first = scroll
      first?.dispatchRawDelta(200f)
      ticks++
      settle()
      assertSame("a tick keeps the place", first, scroll)
      assertEquals(200, scroll?.value)
      kid = "bram"
      settle()
      assertEquals("the next child", 0, scroll?.value)
      kid = "ada"
      settle()
      assertEquals("and back", 0, scroll?.value)
    }
  }
}
