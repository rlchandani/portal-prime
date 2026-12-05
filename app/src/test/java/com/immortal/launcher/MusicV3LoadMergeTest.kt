/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.youtube.YtLoaded
import com.immortal.launcher.youtube.YtResult
import org.junit.Assert.assertEquals
import org.junit.Test

/** A library shelf keeps the cached list when its refresh fails. */
class MusicV3LoadMergeTest {
  private val cached: YtResult<YtLoaded<List<String>>> = YtResult.Ok(YtLoaded(listOf("Road trip"), 1L, isRefreshing = true))

  @Test fun offlineAfterTheCacheKeepsTheListAndStopsRefreshing() {
    assertEquals(YtResult.Ok(YtLoaded(listOf("Road trip"), 1L, isRefreshing = false)), MusicV3LoadMerge.next(cached, YtResult.Offline))
    assertEquals(YtResult.Ok(YtLoaded(listOf("Road trip"), 1L, isRefreshing = false)), MusicV3LoadMerge.next(cached, YtResult.Resting))
  }

  @Test fun aFreshListReplacesTheCachedOne() {
    val fresh = YtResult.Ok(YtLoaded(listOf("Road trip", "Dinner"), 2L, isRefreshing = false))
    assertEquals(fresh, MusicV3LoadMerge.next(cached, fresh))
  }

  @Test fun nothingShownLetsTheErrorThrough() {
    assertEquals(YtResult.Offline, MusicV3LoadMerge.next<List<String>>(null, YtResult.Offline))
  }

  @Test fun aRevokedSignInAlwaysShows() {
    assertEquals(YtResult.NeedsSignIn, MusicV3LoadMerge.next(cached, YtResult.NeedsSignIn))
  }
}
