/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One automatic run against a pretend GitHub: which release is tried, and what a failure costs. */
class OtaReleaseRunTest {
  private val day = 24 * 60 * 60_000L

  private fun release(code: Long) = OtaManifest("com.immortal.launcher", code, "1.$code", "ab".repeat(32), 1_000,
      "https://github.com/rlchandani/portal-prime/releases/download/hearthpane-v1.$code/hearthpane.apk", 24, "")

  /** 10, 11 and 12 are past a wait of three days; 13, the newest, isn't. */
  private val log = OtaReleaseLog(listOf(6L, 5L, 4L, 1L).mapIndexed { i, days -> OtaSeen(release(10L + i), days * day) }, 0L)

  private inner class GitHub(private val answers: Map<Long, IOException>) {
    val tried = mutableListOf<Long>()
    val gone = mutableListOf<Long>()
    /** The gone ones reported while the newest was known to be missing. */
    val goneWithNewest = mutableListOf<Long>()
    var installed: Long? = null

    fun run(log: OtaReleaseLog, latest: Long, days: Int = 3, missing: Long? = null) =
        OtaReleaseRun.run(days, release(latest), log, missing, gone = { release, newestMissing ->
          gone += release.versionCode
          if (newestMissing) goneWithNewest += release.versionCode
        }) { choice ->
          val code = choice.manifest.versionCode
          tried += code
          // As the updater does: only "gone" leaves the install, every other failure ends in its state.
          when (val failure = answers[code]) {
            null -> { installed = code }
            is OtaGoneException -> throw failure
            else -> Unit
          }
        }
  }

  private fun answer(code: Int) = OtaHttp.refusal(release(12).apkUrl, code)
  private fun codes(log: OtaReleaseLog) = log.seen.map { it.manifest.versionCode }

  @Test fun aDeletedReleaseIsDroppedAndTheNextOneTried() {
    listOf(404, 410).forEach { code ->
      val github = GitHub(mapOf(12L to answer(code)))
      val outcome = github.run(log, latest = 13)
      assertEquals(listOf(12L, 11L), github.tried)
      assertEquals(listOf(12L), github.gone)
      assertEquals("the newest one is fine", emptyList<Long>(), github.goneWithNewest)
      assertEquals(11L, github.installed)
      assertEquals(listOf(10L, 11L, 13L), codes(outcome.log))
      assertFalse(outcome.waits)
      assertNull(outcome.missingLatest)
    }
  }

  @Test fun whenAllThatAreOverAreGoneTheRestKeepWaiting() {
    val github = GitHub((10L..12L).associateWith { answer(404) })
    val outcome = github.run(log, latest = 13)
    assertEquals(listOf(12L, 11L, 10L), github.tried)
    assertEquals(OtaReleaseOutcome(log.copy(seen = listOf(log.seen.last())), null, waits = true), outcome)
  }

  @Test fun anUncertainFailureDropsNothingAndTriesNothingElse() {
    val failures = listOf(SocketTimeoutException("timeout"), UnknownHostException("github.com"), answer(500), answer(502),
        answer(503), answer(403), answer(429))
    failures.forEach { failure ->
      val github = GitHub(mapOf(12L to failure))
      assertEquals("$failure", OtaReleaseOutcome(log, null, waits = false), github.run(log, latest = 13))
      assertEquals(listOf(12L), github.tried)
    }
  }

  @Test fun onlyGitHubsOwnAnswerForAReleaseFileMeansGone() {
    assertTrue(answer(404) is OtaGoneException)
    assertTrue(answer(410) is OtaGoneException)
    assertFalse(OtaHttp.refusal("https://release-assets.githubusercontent.com/x", 404) is OtaGoneException)
    assertFalse(OtaHttp.refusal(OtaConstants.FEED_URL, 404) is OtaGoneException)
  }

  @Test fun theNewestReleaseIsPassedOverOnlyUntilTheNextCheck() {
    val github = GitHub(mapOf(12L to answer(404)))
    val upTo12 = log.copy(seen = log.seen.dropLast(1))
    val outcome = github.run(upTo12, latest = 12)
    assertEquals("the older one is tried instead", 11L, github.installed)
    assertEquals("it stays, with its wait counted", upTo12, outcome.log)
    assertEquals(12L, outcome.missingLatest)
    // Until the check it isn't asked for again; after it (nothing missing any more) it is, without a new wait.
    val later = GitHub(emptyMap())
    later.run(outcome.log, latest = 12, missing = outcome.missingLatest)
    assertEquals(listOf(11L), later.tried)
    val checked = GitHub(emptyMap())
    checked.run(OtaReleaseWait.sighted(outcome.log, release(12), 0L), latest = 12)
    assertEquals(12L, checked.installed)
  }

  @Test fun anOlderGoneReleaseStillSaysTheNewestIsMissing() {
    val upTo12 = log.copy(seen = log.seen.dropLast(1))
    val sameRun = GitHub(mapOf(12L to answer(404), 11L to answer(404)))
    sameRun.run(upTo12, latest = 12)
    assertEquals(listOf(12L, 11L), sameRun.goneWithNewest)
    assertEquals(10L, sameRun.installed)
    // The newest was found missing in an earlier run and isn't asked for again before the next check.
    val laterRun = GitHub(mapOf(11L to answer(404)))
    laterRun.run(upTo12, latest = 12, missing = 12L)
    assertEquals(listOf(11L), laterRun.goneWithNewest)
  }

  @Test fun withoutAWaitAMissingReleaseIsTriedOnceAsBefore() {
    val github = GitHub(mapOf(13L to answer(404)))
    val outcome = github.run(OtaReleaseLog(), latest = 13, days = 0)
    assertEquals(listOf(13L), github.tried)
    assertEquals(listOf(13L), github.goneWithNewest)
    assertEquals(OtaReleaseOutcome(OtaReleaseLog(), null, waits = false), outcome)
  }
}
