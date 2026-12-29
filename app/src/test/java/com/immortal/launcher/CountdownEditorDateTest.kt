/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.SharedPreferences
import java.util.Calendar
import java.util.GregorianCalendar
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito

/** What Settings' Add and Save buttons call, with generated preferences and no mounted Compose screen. */
class CountdownEditorDateTest {
  @Test fun february31IsRefusedWithoutSaving() = rejected(2, 31, 2026)
  @Test fun april31IsRefusedWithoutSaving() = rejected(4, 31, 2026)
  @Test fun commonYearFebruary29IsRefusedWithoutSaving() = rejected(2, 29, 2026)
  @Test fun nonLeapCenturyFebruary29IsRefusedWithoutSaving() = rejected(2, 29, 2100)
  @Test fun yearlyFebruary30IsRefusedWithoutSaving() = rejected(2, 30, 2026, yearly = true)
  @Test fun blankNameKeepsItsExistingError() =
      rejected(2, 28, 2026, name = "  ", expectedError = "Enter a name.")
  @Test fun ordinaryFebruary28Saves() = accepted(2, 28, 2026)
  @Test fun leapYearFebruary29Saves() = accepted(2, 29, 2028)
  @Test fun yearlyFebruary29Saves() = accepted(2, 29, 2026, yearly = true)
  @Test fun existingLongNamePolicyRemains() = accepted(6, 1, 2026, name = "x".repeat(81))

  @Test fun changingADateSavesItUnderTheSameId() {
    val fixture = Fixture()
    val existing = CountdownConfig.load(fixture.context)
    val opened = existing[1]
    val draft = CountdownDraft.of(opened, today)
    assertEquals("Choose a valid date for this month and year.", saveSettingsCountdown(fixture.context, draft, opened))
    assertEquals(0, fixture.writes)
    assertNull(saveSettingsCountdown(fixture.context, draft.copy(day = "30"), opened))
    assertEquals(listOf(existing[0], opened.copy(day = 30)), CountdownConfig.load(fixture.context))
    assertEquals(1, fixture.writes)
  }

  @Test fun changingACountdownThatIsGoneOrDifferentSaysSoAndSavesNothing() {
    val fixture = Fixture()
    val opened = CountdownConfig.load(fixture.context)[0]
    val draft = CountdownDraft.of(opened, today).copy(name = "Mine")
    CountdownConfig.change(fixture.context, opened, opened.copy(day = 30))
    val changed = fixture.raw
    assertEquals(CountdownSave.CHANGED.message, saveSettingsCountdown(fixture.context, draft, opened))
    assertEquals(changed, fixture.raw)
    CountdownConfig.remove(fixture.context, opened.id)
    val gone = fixture.raw
    assertEquals(CountdownSave.GONE.message, saveSettingsCountdown(fixture.context, draft, opened))
    assertEquals(gone, fixture.raw)
  }

  private fun rejected(
      month: Int, day: Int, year: Int, yearly: Boolean = false, name: String = "Draft",
      expectedError: String = "Choose a valid date for this month and year.",
  ) {
    val fixture = Fixture()
    assertEquals(expectedError, saveSettingsCountdown(fixture.context, draft(month, day, year, yearly, name)))
    assertEquals(0, fixture.writes)
    assertEquals(SAVED, fixture.raw)
    Mockito.verify(fixture.prefs, Mockito.never()).edit()
  }

  private fun accepted(
      month: Int, day: Int, year: Int, yearly: Boolean = false, name: String = "Draft",
  ) {
    val fixture = Fixture()
    val existing = CountdownConfig.load(fixture.context)
    assertNull(saveSettingsCountdown(fixture.context, draft(month, day, year, yearly, name)))
    val saved = CountdownConfig.load(fixture.context)
    assertEquals(1, fixture.writes)
    assertEquals(existing, saved.dropLast(1))
    val added = saved.last()
    assertEquals(CountdownConfig.Event(added.id, name, "🎂", month, day,
        if (yearly) 0 else year), added)
  }

  private val today = GregorianCalendar(2026, Calendar.DECEMBER, 29)

  private fun draft(month: Int, day: Int, year: Int, yearly: Boolean, name: String) =
      CountdownDraft(name, "🎂", month.toString(), day.toString(), year.toString(), yearly)

  private class Fixture {
    val context = Mockito.mock(Context::class.java)
    val prefs = Mockito.mock(SharedPreferences::class.java)
    var raw = SAVED
    var writes = 0

    init {
      Mockito.`when`(context.getSharedPreferences("immortal_countdown", Context.MODE_PRIVATE))
          .thenReturn(prefs)
      Mockito.`when`(prefs.getString("events", null)).thenAnswer { raw }
      Mockito.`when`(prefs.edit()).thenAnswer {
        val editor = Mockito.mock(SharedPreferences.Editor::class.java, Mockito.RETURNS_SELF)
        var staged: String? = null
        Mockito.`when`(editor.putString(Mockito.eq("events"), Mockito.anyString())).thenAnswer {
          staged = it.getArgument(1)
          editor
        }
        Mockito.doAnswer { raw = checkNotNull(staged); writes++; null }.`when`(editor).apply()
        editor
      }
    }
  }

  private companion object {
    const val SAVED = """[
      {"id":11,"label":"Saved","emoji":"A","month":12,"day":31,"year":2032},
      {"id":13,"label":"Legacy invalid date","emoji":"L","month":4,"day":31,"year":2026}
    ]"""
  }
}
