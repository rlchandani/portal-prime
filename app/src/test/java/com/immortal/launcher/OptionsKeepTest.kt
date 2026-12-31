/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.immortal.launcher.AlpacaClient.OptionAnswer
import com.immortal.launcher.AlpacaClient.OptionContract
import com.immortal.launcher.OptionsScanner.Answer
import com.immortal.launcher.OptionsScanner.Hit
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** The Options card says "No contracts in band" only when Alpaca said so. */
class OptionsKeepTest {
  private companion object {
    const val MINUTE = 60_000L
    const val HOUR = 60 * MINUTE
    const val DAY = 24 * HOUR
    val HIT = Hit("AAPL", "2027-01-15", true, 300.0, 0.25, 0.3, 1.1)
    val GOOD = Answer.Hits(listOf(HIT))
    val NOTHING = Answer.Hits(emptyList())
    val ASKED = OptionsAsked(listOf("AAPL"), true, "call", 0.2, 0.3, 45)
  }

  private fun contract(symbol: String, delta: Double) = OptionContract(symbol, delta, 0.3, 1.0, 1.2, 1.1)
  private val fits = OptionAnswer.Contracts(listOf(contract("AAPL270115C00300000", 0.25)))
  private val fitsNot = OptionAnswer.Contracts(listOf(contract("MSFT270115C00300000", 0.9)))

  private fun time(kept: OptionsKeep?, nowMs: Long, names: Boolean = true) =
      kept?.timeText(nowMs, nowMs, use24 = true, maxRows = 5, TimeZone.getTimeZone("UTC"), Locale.US, names)

  // --- one request ---

  private fun page(code: Int, body: String?) =
      Mockito.mockStatic(Log::class.java).use { AlpacaClient.optionPage(Http.Outcome(code, body)).answer }

  @Test fun failedRefusedAndEmptyAreThreeThings() {
    for (code in listOf(Http.NO_RESPONSE, 429, 500)) assertEquals("HTTP $code", OptionAnswer.Failed, page(code, null))
    assertEquals("a login page", OptionAnswer.Failed, page(200, "<html>Sign in to this Wi-Fi</html>"))
    for (code in listOf(401, 403)) assertEquals("HTTP $code", OptionAnswer.Refused, page(code, null))
    assertEquals(OptionAnswer.Contracts(emptyList()), page(200, "{\"snapshots\":{}}"))
  }

  @Test fun withoutKeysNothingIsAskedFor() {
    val prefs = ScreensaverTestPrefs()
    Mockito.`when`(prefs.context.getSharedPreferences("immortal_alpaca", Context.MODE_PRIVATE)).thenReturn(prefs)
    assertEquals(OptionAnswer.Refused, AlpacaClient.fetchOptionChain(prefs.context, "AAPL", "call", "2026-12-30", "2027-02-13"))
    assertEquals(Answer.Refused, OptionsScanner.scan(prefs.context, listOf("AAPL"), "call", 0.2, 0.3, 45))
  }

  // --- all symbols together ---

  private fun scan(vararg answers: OptionAnswer) =
      OptionsScanner.answerOf(answers.mapIndexed { i, a -> listOf("AAPL", "MSFT")[i] to a }, isCall = true, deltaMin = 0.2, deltaMax = 0.3)

  @Test fun theSymbolsThatAnsweredAreShown() {
    for (other in listOf(OptionAnswer.Failed, OptionAnswer.Refused)) {
      val answer = scan(fits, other) as Answer.Hits
      assertEquals(listOf(300.0), answer.hits.map { it.strike })
      assertFalse("there may be more", answer.whole)
      assertEquals(setOf("MSFT"), answer.missing)
    }
    assertEquals(Answer.Hits((scan(fits, fitsNot) as Answer.Hits).hits), scan(fits, fitsNot))
    val page = scan(fits.copy(whole = false)) as Answer.Hits
    assertEquals("its new rows count", false to emptySet<String>(), page.whole to page.missing)
  }

  @Test fun nothingInBandNeedsEveryAnswer() {
    fun words(answer: Answer) = OptionsKeep.after(null, answer, 0L).words
    assertEquals(NOTHING, scan(fitsNot, fitsNot))
    assertEquals("No contracts in band", words(scan(fitsNot, fitsNot)))
    assertEquals("Couldn't load", words(scan(fitsNot, OptionAnswer.Failed)))
    assertEquals("a page is missing", "Couldn't load", words(scan(fitsNot.copy(whole = false))))
    assertEquals(Answer.Failed, scan(OptionAnswer.Failed, OptionAnswer.Failed))
    assertEquals(Answer.Refused, scan(OptionAnswer.Refused, OptionAnswer.Refused))
  }

  // --- what is kept ---

  @Test fun whatTheCardSays() {
    val never = OptionsKeep.after(null, Answer.Failed, MINUTE)
    assertEquals("Couldn't load", never.words)
    assertNull(time(never, MINUTE))
    assertEquals("No contracts in band", OptionsKeep.after(never, NOTHING, MINUTE).words)
    assertEquals("No quotes", OptionsKeep.after(null, Answer.Refused, MINUTE).words)
  }

  @Test fun aFailureKeepsTheResultWithItsTime() {
    val good = OptionsKeep.after(null, GOOD, 5 * MINUTE)
    assertNull("the latest result needs no time", time(good, 6 * MINUTE))
    val failed = OptionsKeep.after(good, Answer.Failed, HOUR + 5 * MINUTE)
    assertEquals(listOf(HIT), failed.hits)
    assertEquals("As of 00:05", time(failed, HOUR + 5 * MINUTE))
    val empty = OptionsKeep.after(OptionsKeep.after(null, NOTHING, 5 * MINUTE), Answer.Failed, HOUR)
    assertEquals("No contracts in band" to "As of 00:05", empty.words to time(empty, HOUR))
  }

  @Test fun aSymbolThatFailsKeepsItsRowsWithTheirOwnTime() {
    val msft = HIT.copy(underlying = "MSFT", delta = 0.24)
    val full = OptionsKeep.after(null, Answer.Hits(listOf(HIT, msft)), 5 * MINUTE)
    val newer = HIT.copy(delta = 0.22)
    val partly = Answer.Hits(listOf(newer), whole = false, missing = setOf("MSFT"))
    fun next(before: OptionsKeep, answer: Answer, at: Long) = OptionsKeep.after(before, answer, at) { OptionsScanner.nearest(it, 0.2, 0.3) }
    val first = next(full, partly, HOUR)
    assertEquals("still the closest to the middle first", listOf(msft, newer), first.hits)
    assertEquals("As of 00:05: MSFT", time(first, HOUR))
    assertEquals("a row that is not on the card is not named", null,
        first.copy(hits = listOf(newer, msft)).timeText(HOUR, HOUR, use24 = true, maxRows = 1, TimeZone.getTimeZone("UTC"), Locale.US))
    val second = next(first, partly, 2 * HOUR)
    assertEquals("its rows get no younger", "As of 00:05: MSFT", time(second, 2 * HOUR))
    assertEquals("As of 00:05: MSFT · As of 02:00: AAPL", time(next(second, Answer.Failed, 3 * HOUR), 3 * HOUR))
    val whole = next(second, GOOD, 3 * HOUR)
    assertEquals(listOf(HIT) to null, whole.hits to time(whole, 3 * HOUR))
    val late = 4 * DAY + 5 * MINUTE
    assertEquals("too old", listOf(newer), next(next(second, partly, late - 1), partly, late).hits)
  }

  @Test fun aSymbolThatAnsweredWithNothingLosesItsRowsThoughAnotherFails() {
    val good = OptionsKeep.after(null, GOOD, 5 * MINUTE)
    val now = OptionsKeep.after(good, Answer.Hits(emptyList(), whole = false, missing = setOf("MSFT")), HOUR)
    assertTrue(now.hits.isEmpty())
    assertEquals("the scan of 00:05 had a row", "Couldn't load" to null, now.words to time(now, HOUR))
    val nothing = OptionsKeep.after(OptionsKeep.after(null, NOTHING, 5 * MINUTE), now.latest, HOUR)
    assertEquals("that of 00:05 had none", "No contracts in band" to "As of 00:05", nothing.words to time(nothing, HOUR))
  }

  @Test fun theLastRowsOfAMissingSymbolDoNotTurnIntoNothingInBand() {
    val partly = Answer.Hits(emptyList(), whole = false, missing = setOf("AAPL"))
    val kept = OptionsKeep.after(OptionsKeep.after(null, GOOD, 0L), partly, HOUR)
    assertEquals(listOf(HIT), kept.hits)
    val late = kept.current(4 * DAY)
    assertEquals("Couldn't load" to null, late?.words to time(late, 4 * DAY))
  }

  @Test fun theShortTimeHasNoSymbolsAndIsTheOldest() {
    val msft = HIT.copy(underlying = "MSFT")
    val full = OptionsKeep.after(null, Answer.Hits(listOf(HIT, msft)), 5 * MINUTE)
    assertNull(time(full, 6 * MINUTE, names = false))
    val some = OptionsKeep.after(full, GOOD.copy(whole = false, missing = setOf("MSFT")), HOUR)
    assertEquals("As of 00:05: MSFT" to "Some as of 00:05", time(some, HOUR) to time(some, HOUR, names = false))
    val all = OptionsKeep.after(some, Answer.Failed, 2 * HOUR)
    assertEquals("As of 01:00: AAPL · As of 00:05: MSFT" to "As of 00:05", time(all, 2 * HOUR) to time(all, 2 * HOUR, names = false))
  }

  @Test fun theNamesGoBeforeTheLineIsCut() {
    fun line(room: Int) = asOfThatFits("As of 00:05: MSFT", "Some as of 00:05", room) { it.length }
    assertEquals("As of 00:05: MSFT", line(17))
    assertEquals("Some as of 00:05", line(16))
  }

  @Test fun oneSymbolThatAlwaysFailsDoesNotMakeAllBeReadMoreOften() {
    val partly = GOOD.copy(whole = false, missing = setOf("MSFT"))
    fun waits(answer: Answer) = (1..7).map { OptionsKeep.after(null, answer, 0L).waitMs(it, 0L) / MINUTE }
    assertEquals(listOf(1L, 2L, 5L, 15L, 60L, 60L, 60L), waits(partly))
    assertEquals("also when the others have nothing", waits(partly), waits(partly.copy(hits = emptyList())))
    assertEquals("nothing answers", listOf(1L, 2L, 5L, 15L, 30L, 30L, 30L), waits(Answer.Failed))
  }

  @Test fun refusedKeysAndFourDaysEndIt() {
    val good = OptionsKeep.after(null, GOOD, 0L)
    val refused = OptionsKeep.after(good, Answer.Refused, HOUR)
    assertTrue(refused.hits.isEmpty())
    assertEquals("Couldn't load", OptionsKeep.after(refused, Answer.Failed, 2 * HOUR).words)
    assertEquals("Couldn't load", OptionsKeep.after(good, Answer.Failed, 4 * DAY).words)
    assertNull(good.current(4 * DAY))
  }

  @Test fun anOverdueResultGetsItsTimeWithoutARequest() {
    val good = OptionsKeep.after(null, GOOD, 0L)
    val wait = good.redrawInMs(10 * MINUTE, wallMs = 0L)!!
    assertNull(time(good, 10 * MINUTE + wait - 1))
    assertEquals("As of 00:00", time(good, 10 * MINUTE + wait))
  }

  @Test fun failuresAreRetriedMoreAndMoreSlowly() {
    var misses = 0
    val waits = listOf(GOOD, Answer.Failed, Answer.Failed, GOOD.copy(whole = false), NOTHING, Answer.Refused, GOOD).map { answer ->
      misses = OptionsKeep.misses(misses, answer)
      OptionsKeep.after(null, answer, 0L).waitMs(misses, 0L) / MINUTE
    }
    assertEquals(listOf(60L, 1L, 2L, 5L, 15L, 60L, 60L), waits)
  }

  // --- on the card ---

  @Test fun theNetworkComingBackEndsTheWaitWhenSomethingWasMissing() {
    for ((answer, scans) in listOf(Answer.Failed to 2, GOOD.copy(whole = false) to 2, GOOD to 1)) {
      var active by mutableStateOf(true)
      var online = false
      var count = 0
      HomeComposition().run({
        CompositionLocalProvider(LocalApprovedLauncherPageActive provides active) {
          keptOptions(ASKED, online = { online }) { count++; answer }
        }
      }) { settle ->
        settle()
        active = false // looks at the network again at once on return, not after its pause
        settle()
        online = true
        active = true
        settle()
        assertEquals("$answer", scans, count)
      }
    }
  }

  @Test fun otherSettingsOrKeysDropTheResultAtOnce() {
    val prefs = ScreensaverTestPrefs(mapOf("key_id" to "generated-id", "key_secret" to "generated-secret"))
    Mockito.`when`(prefs.context.getSharedPreferences("immortal_alpaca", Context.MODE_PRIVATE)).thenReturn(prefs)
    var asked by mutableStateOf(ASKED)
    var answer: Answer? = GOOD
    var kept: OptionsKeep? = null
    HomeComposition().run({ kept = keptOptions(asked, online = { true }) { answer ?: awaitCancellation() } }) { settle ->
      settle()
      assertEquals(listOf(HIT), kept?.hits)
      answer = null
      asked = ASKED.copy(deltaMax = 0.4)
      settle()
      assertNull("scanning again", kept)
      answer = GOOD
      asked = ASKED
      settle()
      assertEquals(listOf(HIT), kept?.hits)
      answer = Answer.Failed
      AlpacaConfig.setCredentials(prefs.context, "another-id", "another-secret")
      settle()
      assertEquals("Couldn't load", kept?.words)
    }
  }
}
