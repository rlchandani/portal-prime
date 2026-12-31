/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** "Downloading …, 42%" and, for a week after the update, what it brought. */
class OtaWhatsNewTest {
  private val context = PrefsPortal().context
  private val now = SavedRows.CLOCK_SET_MS + 30 * DAY
  private val base = OtaState(installedVersionCode = 10, installedVersionName = "1.10")

  private fun release(code: Long, notes: String = "Faster photos.") = OtaManifest("com.immortal.launcher", code,
      "1.$code", "a".repeat(64), 1_000, "https://github.com/x/y/releases/download/v/app.apk", 29, notes)

  private fun shown(installed: Long, at: Long) = OtaWhatsNewStore.current(context, installed, at)

  @Test fun afterTheUpdateItIsShownForSevenDays() {
    OtaWhatsNewStore.installing(context, release(11))
    assertNull("the old version still runs", shown(10, now))
    assertEquals("Faster photos.", shown(11, now + DAY))
    assertEquals("Faster photos.", shown(11, now + 8 * DAY - 1))
    assertNull(shown(11, now + 8 * DAY))
    assertNull("and stays gone when the clock goes back", shown(11, now + DAY))
  }

  @Test fun afterAFailedInstallThereAreNone() {
    OtaWhatsNewStore.installing(context, release(11))
    repeat(3) { assertNull(shown(10, now + it * DAY)) }
  }

  @Test fun anotherVersionNeverGetsThem() {
    OtaWhatsNewStore.installing(context, release(11))
    assertNull("12 came by cable", shown(12, now))
    assertNull("forgotten", shown(11, now))
  }

  @Test fun aReleaseWithoutNotesShowsNothingNotEvenOldOnes() {
    OtaWhatsNewStore.installing(context, release(11))
    OtaWhatsNewStore.installing(context, release(12, notes = " \n "))
    assertNull(shown(12, now))
    assertNull(shown(11, now))
  }

  @Test fun aClockSetBackStartsTheWeekAgainInsteadOfShowingItForever() {
    OtaWhatsNewStore.installing(context, release(11))
    shown(11, now)
    val back = now - 20 * DAY
    assertEquals("Faster photos.", shown(11, back))
    assertNull(shown(11, back + 7 * DAY))
  }

  @Test fun aClockThatIsNotSetYetDoesNotUseUpTheWeek() {
    OtaWhatsNewStore.installing(context, release(11))
    assertEquals("Faster photos.", shown(11, 5_000))
    assertEquals("Faster photos.", shown(11, now))
    assertEquals("Faster photos.", shown(11, now + 6 * DAY))
  }

  @Test fun theNotesAreOneParagraph() {
    assertEquals("Faster photos. Fewer taps.", OtaWhatsNew.of(release(11, " Faster photos.\n\n  Fewer taps.\n"))?.notes)
  }

  // --- the card ---

  @Test fun theRowTellsHowFarTheDownloadIs() {
    val loading = base.copy(phase = OtaPhase.DOWNLOADING, available = release(12), installing = release(11))
    assertEquals("Downloading Hearthpane 1.11…", OtaCopy.row(loading, null).subtitle)
    assertEquals("Downloading Hearthpane 1.11, 42%", OtaCopy.row(loading.copy(downloadPercent = 42), null).subtitle)
    assertFalse("42" in OtaCopy.row(loading.copy(phase = OtaPhase.INSTALLING, downloadPercent = 42), null).subtitle)
  }

  @Test fun theLineGivesWayToANewerVersion() {
    val state = base.copy(phase = OtaPhase.UP_TO_DATE, whatsNew = "Faster photos.")
    assertEquals("New in this version: Faster photos.", OtaCopy.whatsNew(state))
    assertNull(OtaCopy.whatsNew(state.copy(phase = OtaPhase.AVAILABLE, available = release(12))))
    assertNull(OtaCopy.whatsNew(base))
  }

  @Test fun thePhoneReadsWhatItDidBefore() {
    val plain = OtaWire.toJson(base)
    val more = OtaWire.toJson(base.copy(downloadPercent = 42, whatsNew = "Faster photos."))
    assertEquals(plain.toString(), more.toString())
    assertEquals("idle", JSONObject(more.toString()).getString("status"))
  }

  private companion object {
    const val DAY = 24 * 60 * 60_000L
  }
}
