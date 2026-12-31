/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When an update is downloaded, on a full disk and after broken downloads. */
class OtaDownloadGateTest {
  private val minute = 60_000L
  private val hour = 60 * minute
  private val size = 180L * 1024 * 1024
  private val needed = 2 * size + 100L * 1024 * 1024
  private var free: () -> Long = { needed }
  private var elapsed = 5 * minute
  private var wall = 1_804_270_320_000L
  private var tightAt: Long? = null
  private var gate: OtaDownloadGate = gate()

  private fun gate(): OtaDownloadGate = OtaDownloadGate({ free() }, { elapsed }, { wall }, { tightAt }, { tightAt = it })
  private fun pass(ms: Long) { elapsed += ms; wall += ms }
  private fun auto() = gate.refusal(size, manual = false)
  private fun manual() = gate.refusal(size, manual = true)
  /** An automatic download that broke off, and how long the next one waits. */
  private fun breaksOff(version: Long = 251): Long {
    assertEquals(OtaError.DOWNLOAD, gate.failed(version, size, manual = false))
    val from = elapsed
    while (gate.paused(version)) pass(minute)
    return elapsed - from
  }

  @Test fun exactlyEnoughIsEnoughAndOneByteLessIsNot() {
    assertNull(auto())
    assertNull(manual())
    free = { needed - 1 }
    assertEquals(OtaError.NO_SPACE, auto())
    assertEquals("asked for by hand too", OtaError.NO_SPACE, manual())
  }

  @Test fun whenTheSpaceIsNotKnownItIsTried() {
    for (answer in listOf<() -> Long>({ 0L }, { -1L }, { throw SecurityException() })) {
      free = answer
      assertNull(auto())
      assertNull(manual())
      assertEquals("a broken download is just that", OtaError.DOWNLOAD, gate.failed(251, size, manual = true))
    }
  }

  @Test fun freedSpaceCountsAtOnce() {
    free = { needed - 1 }
    assertEquals(OtaError.NO_SPACE, auto())
    assertFalse("nothing was downloaded, so nothing waits", gate.paused(251))
    pass(15 * minute)
    free = { needed }
    assertNull(auto())
    assertNull("full again later: a new day starts then", tightAt)
  }

  /** What an update needs is an estimate; were it too high, the Portal would never update again. */
  @Test fun onceADayItIsTriedAnyway() {
    free = { needed - 1 }
    var tries = 0
    repeat(3 * 24 * 4 + 1) {
      if (auto() == null) {
        tries++
        assertEquals("the reason is the space", OtaError.NO_SPACE, gate.failed(251, size, manual = false))
      }
      if (it % 40 == 0) gate = gate() // the app starts anew every ten hours
      pass(15 * minute)
    }
    assertEquals(3, tries)
  }

  @Test fun aClockSetBackDoesNotHoldItForever() {
    free = { needed - 1 }
    assertEquals(OtaError.NO_SPACE, auto())
    wall -= 400 * 24 * hour
    assertNull(auto())
    assertEquals(OtaError.NO_SPACE, auto())
  }

  @Test fun askingByHandDoesNotPutOffTheDailyTry() {
    free = { needed - 1 }
    auto()
    pass(23 * hour)
    assertEquals(OtaError.NO_SPACE, manual())
    pass(hour)
    assertEquals(OtaError.NO_SPACE, manual())
    assertNull(auto())
  }

  @Test fun brokenDownloadsWaitLongerEachTime() {
    assertEquals(listOf(15 * minute, 30 * minute, hour, 6 * hour, 6 * hour), List(5) { breaksOff() })
  }

  @Test fun aNightOfPoorWifiDoesNotCostTheNextNight() {
    repeat(3) { breaksOff() }
    pass(6 * hour)
    assertEquals("six hours after the last pause it still counts", 6 * hour, breaksOff())
    pass(6 * hour + minute)
    assertEquals(listOf(15 * minute, 30 * minute), List(2) { breaksOff() })
  }

  @Test fun anotherVersionStartsOver() {
    repeat(3) { breaksOff() }
    gate.failed(251, size, manual = false)
    assertTrue(gate.paused(251))
    assertFalse(gate.paused(252))
    assertEquals(15 * minute, breaksOff(252))
  }

  @Test fun aFinishedDownloadStartsOver() {
    repeat(3) { breaksOff() }
    gate.downloaded()
    assertEquals(15 * minute, breaksOff())
  }

  @Test fun byHandItNeitherWaitsNorMakesTheOthersWait() {
    gate.failed(251, size, manual = true)
    assertFalse(gate.paused(251))
    gate.failed(251, size, manual = false)
    assertNull(manual())
  }

  @Test fun aDiskThatFilledUpDuringTheDownloadIsSaidSo() {
    assertNull(auto())
    free = { 1L }
    assertEquals(OtaError.NO_SPACE, gate.failed(251, size, manual = false))
    assertFalse(gate.paused(251))
  }

  /** A release GitHub took back never comes here: it is dropped, and the next one is tried without a pause. */
  @Test fun aGoneReleaseKeepsItsOwnPath() {
    val url = "https://github.com/rlchandani/portal-prime/releases/download/hearthpane-v1.251/hearthpane.apk"
    val older = OtaManifest("com.immortal.launcher", 251, "1.251", "ab".repeat(32), size, url, 24, "")
    val log = OtaReleaseLog(listOf(OtaSeen(older.copy(versionCode = 250), 9 * 24 * hour), OtaSeen(older, 8 * 24 * hour)), 0L)
    val tried = mutableListOf<Long>()
    OtaReleaseRun.run(3, older.copy(versionCode = 252), log, null, gone = { _, _ -> }) { choice ->
      val version = choice.manifest.versionCode
      if (!gate.paused(version) && gate.refusal(choice.manifest.size, manual = false) == null) {
        tried += version
        val failure: IOException = if (version == 251L) OtaHttp.refusal(url, 404) else IOException("reset")
        if (failure is OtaGoneException) throw failure
        gate.failed(version, size, manual = false)
      }
    }
    assertEquals(listOf(251L, 250L), tried)
    assertFalse(gate.paused(251))
    assertTrue(gate.paused(250))
  }

  @Test fun theTextNamesTheWayOut() {
    val row = OtaCopy.row(OtaState(installedVersionCode = 1, installedVersionName = "1.0", phase = OtaPhase.FAILED, error = OtaError.NO_SPACE), null)
    assertEquals("There isn't enough free space for the update. Remove an app or some photos.", row.subtitle)
    assertEquals("no_space", OtaWire.toJson(OtaState(error = OtaError.NO_SPACE)).getJSONObject("error").getString("code"))
  }
}
