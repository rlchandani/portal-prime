/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeRebuildLimitTest {
  private val limit = YouTubeRebuildLimit()
  private var now = 1_000L

  /** A player that is ready after two seconds and dies [livedMs] later. */
  private fun diesAfter(livedMs: Long): Boolean {
    now += 2_000
    limit.ready(now)
    now += livedMs
    return limit.mayRebuild(now)
  }

  @Test fun aPlayerThatIsReadyAndDiesEachTimeIsGivenUp() {
    assertTrue(diesAfter(500))
    assertTrue(diesAfter(500))
    assertFalse(diesAfter(500))
  }

  @Test fun soIsOneThatNeverGetsReadyHoweverLongItTakes() {
    repeat(2) { now += 300_000; assertTrue(limit.mayRebuild(now)) }
    now += 300_000
    assertFalse(limit.mayRebuild(now))
  }

  @Test fun aMinuteOfLifeStartsTheCountAgain() {
    repeat(2) { assertTrue(diesAfter(500)) }
    assertTrue("it had worked", diesAfter(60_000))
    assertTrue(diesAfter(500))
    assertFalse("and is given up as before", diesAfter(500))
  }

  @Test fun justUnderAMinuteDoesNot() {
    repeat(2) { assertTrue(diesAfter(59_999)) }
    assertFalse(diesAfter(59_999))
  }

  @Test fun theMinuteCountsFromTheFirstReadyOfThisPlayer() {
    repeat(2) { assertTrue(diesAfter(500)) }
    limit.ready(now)
    now += 40_000
    limit.ready(now)
    now += 20_000
    assertTrue("said twice", limit.mayRebuild(now))
    assertTrue(diesAfter(500))
    now += 60_000
    assertFalse("the last player's time isn't this one's", limit.mayRebuild(now))
  }
}
