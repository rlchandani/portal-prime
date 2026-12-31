/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val HOUR = 60 * 60_000L
private const val DAY = 24 * HOUR
private const val PKG = "com.immortal.launcher"

private fun release(code: Int, sha: String = "ab") = OtaManifest(PKG, code.toLong(), "1.$code", sha.repeat(32), 1_000,
    "https://github.com/rlchandani/portal-prime/releases/download/hearthpane-v1.$code/hearthpane.apk", 24, "")

/** A Portal looking at the feed: uptime moves on its own, a restart sets it back to nothing. */
private class Watcher(var log: OtaReleaseLog = OtaReleaseLog(), var uptime: Long = HOUR) {
  fun after(ms: Long) = apply { uptime += ms; log = OtaReleaseWait.counted(log, uptime) }
  fun sees(code: Int) = apply { log = OtaReleaseWait.sighted(log, release(code), uptime) }
  fun restarts(uptimeAtFirstRun: Long = 90_000L) = apply { uptime = uptimeAtFirstRun; log = OtaReleaseWait.counted(log, uptime) }
  fun picks(days: Int): Long? = OtaReleaseWait.choose(days, log.seen.last().manifest, log)?.manifest?.versionCode
}

class OtaReleaseWaitTest {
  private val night = OtaIdleSignals(musicPlaying = false, inCall = false, routineOnScreen = false, sinceTouchMs = null,
      minuteOfDay = 3 * 60, quietHours = false, pendingForMs = 0)

  @Test fun noWaitIsTodaysBehaviour() {
    val logs = listOf(OtaReleaseLog(), Watcher().sees(10).log, Watcher().sees(10).after(9 * DAY).sees(11).log)
    logs.forEach { log ->
      // The newest release at once, whatever the log holds; no overdue time, so the updater's own pending time counts.
      assertEquals(OtaChoice(release(12), null), OtaReleaseWait.choose(OtaWaitConfig.NO_WAIT, release(12), log))
      assertNull(OtaReleaseWait.state(OtaWaitConfig.NO_WAIT, log))
    }
    OtaWait.entries.filter { it != OtaWait.RELEASE_WAIT }.forEach { assertEquals(it, OtaReleaseWait.reason(it, null)) }
    assertNull(OtaReleaseWait.reason(null, null))
  }

  @Test fun aReleaseInstallsWhenItsWaitIsOverAndNotBefore() {
    listOf(1, 3, 7).forEach { days ->
      val portal = Watcher().sees(10)
      assertNull(portal.picks(days))
      assertNull(portal.after(days * DAY - 1).picks(days))
      assertEquals(10L, portal.after(1).picks(days))
    }
  }

  @Test fun seeingTheSameReleaseAgainDoesNotStartItsCountAgain() {
    val portal = Watcher().sees(10)
    repeat(12) { portal.after(6 * HOUR).sees(10) }
    assertEquals(10L, portal.picks(3))
  }

  @Test fun aReleaseADayNeverBlocksAndNeverGoesInEarly() {
    val portal = Watcher()
    (0..20).forEach { day ->
      portal.sees(100 + day)
      // Always exactly three days behind.
      assertEquals(if (day < 3) null else 100L + day - 3, portal.picks(3))
      portal.after(DAY)
    }
  }

  @Test fun theNewestReleaseWhoseWaitIsOverIsTaken() {
    val portal = Watcher().sees(10).after(HOUR).sees(11).after(3 * DAY).sees(12)
    assertEquals(11L, portal.picks(3))
  }

  @Test fun aRestartKeepsTheCountAndTimeSwitchedOffIsNotCounted() {
    val portal = Watcher(uptime = 40 * DAY).sees(10).after(2 * DAY).restarts()
    assertNull(portal.after(DAY - 90_001L).picks(3))
    assertEquals(10L, portal.after(1).picks(3))
  }

  @Test fun dailyRestartsStillReachTheEnd() {
    val portal = Watcher().sees(10)
    repeat(4) { portal.restarts().after(23 * HOUR) }
    assertEquals(10L, portal.picks(3))
  }

  @Test fun aLateFirstRunAfterARestartCountsTooLittleNeverTooMuch() {
    // Uptime is already past the last count, so the restart can't be told: only the difference counts.
    val portal = Watcher(uptime = HOUR).sees(10).restarts(uptimeAtFirstRun = 5 * HOUR)
    assertEquals(4 * HOUR, portal.log.seen.single().ageMs)
  }

  @Test fun noWallClockIsReadAnywhereInTheWait() {
    listOf("OtaReleaseWait.kt", "OtaReleaseStore.kt").forEach { name ->
      val text = source(name)
      listOf("currentTimeMillis", "Calendar", "Date(", "Instant").forEach { assertFalse("$name: $it", it in text) }
    }
  }

  @Test fun aWithdrawnReleaseIsForgotten() {
    // The feed falls back to an older release when the newest one is deleted.
    val portal = Watcher().sees(10).after(DAY).sees(11).after(HOUR).sees(10)
    assertEquals(listOf(10L), portal.log.seen.map { it.manifest.versionCode })
    assertEquals(DAY + HOUR, portal.log.seen.single().ageMs)
  }

  @Test fun anotherApkUnderTheSameVersionWaitsAnew() {
    val log = Watcher().sees(10).after(5 * DAY).log
    val replaced = OtaReleaseWait.sighted(log, release(10, sha = "cd"), log.countedAtMs!!)
    assertEquals(listOf(OtaSeen(release(10, sha = "cd"), 0L)), replaced.seen)
  }

  @Test fun aFullLogKeepsTheOldestAndTheNewest() {
    val portal = Watcher()
    (1..OtaReleaseWait.MAX_SEEN + 20).forEach { portal.sees(it).after(1) }
    val codes = portal.log.seen.map { it.manifest.versionCode }
    assertEquals(OtaReleaseWait.MAX_SEEN, codes.size)
    assertEquals(1L, codes.first())
    assertEquals(OtaReleaseWait.MAX_SEEN + 20L, codes.last())
  }

  @Test fun theNightWindowGraceStartsWhenTheWaitEnds() {
    fun reason(portal: Watcher, days: Int): OtaWait? {
      val choice = OtaReleaseWait.choose(days, release(10), portal.log)!!
      return OtaIdlePolicy.waitReason(night.copy(minuteOfDay = 12 * 60, pendingForMs = choice.overdueMs!!), manual = false)
    }
    val portal = Watcher().sees(10).after(7 * DAY)
    // Seven days known is more than the 72 hours, yet it still prefers the night.
    assertEquals(OtaWait.INSTALL_WINDOW, reason(portal, 7))
    assertEquals(OtaWait.INSTALL_WINDOW, reason(portal.after(OtaConstants.WINDOW_GRACE_MS - 1), 7))
    assertNull(reason(portal.after(1), 7))
  }

  @Test fun theGraceIsReachedWithAReleaseADayToo() {
    val portal = Watcher()
    repeat(5) { portal.sees(100 + it).after(DAY) }
    val choice = OtaReleaseWait.choose(1, release(104), portal.log)!!
    assertEquals(104L, choice.manifest.versionCode)
    assertEquals(4 * DAY, choice.overdueMs)
  }

  @Test fun theStateNamesWhatComesNext() {
    val portal = Watcher().sees(10).after(DAY).sees(11)
    val waiting = OtaReleaseWait.state(3, portal.log)!!
    assertEquals(OtaReleaseWaitState(3, release(10), 2 * DAY), waiting)
    assertTrue(waiting.holding)
    val over = OtaReleaseWait.state(3, portal.after(2 * DAY).log)!!
    assertEquals(OtaReleaseWaitState(3, release(10), 0L), over)
    assertFalse(over.holding)
    assertEquals(OtaReleaseWaitState(3, null, 0L), OtaReleaseWait.state(3, OtaReleaseLog()))
  }

  @Test fun theReasonFollowsTheSetting() {
    val holding = OtaReleaseWaitState(3, release(10), HOUR)
    assertEquals(OtaWait.RELEASE_WAIT, OtaReleaseWait.reason(null, holding))
    assertEquals(OtaWait.RELEASE_WAIT, OtaReleaseWait.reason(OtaWait.MUSIC, holding))
    assertNull(OtaReleaseWait.reason(OtaWait.RELEASE_WAIT, null))
    assertNull(OtaReleaseWait.reason(OtaWait.RELEASE_WAIT, holding.copy(leftMs = 0L)))
    assertEquals(OtaWait.MUSIC, OtaReleaseWait.reason(OtaWait.MUSIC, holding.copy(leftMs = 0L)))
  }

  // --- stored form ---------------------------------------------------------

  private fun decode(text: String, installed: Long = 9) = OtaReleaseCodec.decode(text, PKG, installed, 29)

  @Test fun theLogSurvivesBeingStored() {
    val log = Watcher().sees(10).after(DAY).sees(11).log
    assertEquals(log, decode(OtaReleaseCodec.encode(log)))
    assertEquals(OtaReleaseLog(), decode(OtaReleaseCodec.encode(OtaReleaseLog())))
  }

  @Test fun aReleaseThatWaitedStillHasItsNotes() {
    val told = OtaSeen(release(10).copy(notes = "Faster photos."), DAY)
    val log = OtaReleaseLog(listOf(told), DAY)
    assertEquals(log, decode(OtaReleaseCodec.encode(log)))
  }

  @Test fun whatIsInstalledLeavesTheLog() {
    val log = Watcher().sees(10).after(DAY).sees(11).log
    assertEquals(listOf(11L), decode(OtaReleaseCodec.encode(log), installed = 10).seen.map { it.manifest.versionCode })
  }

  @Test fun aStoredReleasePassesTheFeedsChecksAgain() {
    val json = JSONObject(OtaReleaseCodec.encode(Watcher().sees(10).log))
    json.getJSONArray("seen").getJSONObject(0).getJSONObject("release").put("apkUrl", "https://example.invalid/a.apk")
    assertTrue(decode(json.toString()).seen.isEmpty())
  }

  @Test fun aDamagedEntryCostsOnlyItself() {
    val log = Watcher().sees(10).after(DAY).sees(11).after(DAY).sees(12).log
    val damages = listOf<(JSONObject) -> Unit>(
        { it.getJSONArray("seen").put(1, "scrap") },
        { it.getJSONArray("seen").getJSONObject(1).remove("release") },
        { it.getJSONArray("seen").getJSONObject(1).put("ageMs", "long ago") })
    damages.forEach { damage ->
      val json = JSONObject(OtaReleaseCodec.encode(log)).also(damage)
      var reports = 0
      val kept = OtaReleaseCodec.decode(json.toString(), PKG, 9, 29) { reports++ }
      assertEquals(log.copy(seen = listOf(log.seen[0], log.seen[2])), kept)
      assertEquals(1, reports)
    }
  }

  @Test fun aDamagedCountKeepsTheAges() {
    val log = Watcher().sees(10).after(DAY).log
    val json = JSONObject(OtaReleaseCodec.encode(log)).put("countedAt", "noon")
    assertEquals(OtaReleaseLog(log.seen, null), decode(json.toString()))
  }

  @Test fun anUnreadableLogIsReportedNotGuessed() {
    assertThrows(JSONException::class.java) { decode("not json") }
    assertThrows(JSONException::class.java) { decode("{}") }
  }

  // --- wiring --------------------------------------------------------------

  @Test fun theUpdaterOpensTheLogOnlyWithAWaitAndNeverDelaysAManualInstall() {
    val text = source("OtaUpdater.kt")
    assertTrue("if (waits) OtaReleaseStore.count(" in text)
    assertTrue("if (waits) OtaReleaseStore.sighted(" in text)
    assertTrue("if (days == OtaWaitConfig.NO_WAIT) return null\n    return OtaReleaseWait.state(" in text)
    assertTrue("choice.overdueMs ?: pendingFor(context)" in text)
    assertTrue(text.indexOf("if (trigger == OtaTrigger.INSTALL) return installNow(context, manifest)") in
        0 until text.indexOf("return installWaited("))
  }

  private fun source(name: String): String {
    val path = "src/main/java/com/immortal/launcher/$name"
    return listOf(java.io.File(path), java.io.File("app/$path")).first { it.isFile }.readText()
  }
}
