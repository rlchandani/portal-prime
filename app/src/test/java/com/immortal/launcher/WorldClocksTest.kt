/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import java.util.Date
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** The household's clocks: saved zones, custom names and the "3 hours ahead" line. */
class WorldClocksTest {
  private val prefs = ScreensaverTestPrefs()
  private val context: Context = prefs.context.also {
    Mockito.`when`(it.getSharedPreferences("immortal_settings", Context.MODE_PRIVATE)).thenReturn(prefs)
  }
  private val ny = WorldClock("America/New_York")

  private val exact = { a: String, b: String -> a == b }

  private fun at(iso: String) = Date.from(java.time.Instant.parse(iso))
  private fun tz(id: String) = TimeZone.getTimeZone(id)

  @Test fun clocksSavedBeforeNamesExistedReadAsTheyDid() {
    prefs.edit().putString("world_clock_zones", "America/New_York,Asia/Kolkata").apply()
    val clocks = WorldClocks.load(context)
    assertEquals(listOf("America/New_York", "Asia/Kolkata"), clocks.map { it.zone })
    assertEquals(listOf("New York", "Kolkata"), clocks.map { it.label })
  }

  @Test fun aPortalThatNeverChoseClocksKeepsTheDefaults() =
      assertEquals(ImmortalSettings.DEFAULT_WORLD_CLOCK_ZONES, WorldClocks.load(context).map { it.zone })

  @Test fun namesSurviveCommasQuotesAndReloading() {
    val clocks = listOf(WorldClock("America/New_York", "Mum, Dad & \"Bo\""), WorldClock("Asia/Tokyo"))
    WorldClocks.save(context, clocks)
    assertEquals(clocks, WorldClocks.load(context))
    // The zone list keeps its old format, so an older version still reads it.
    assertEquals("America/New_York,Asia/Tokyo", prefs.getString("world_clock_zones", null))
  }

  @Test fun damagedNamesCostTheNamesNotTheClocks() {
    prefs.edit().putString("world_clock_zones", "Asia/Tokyo").putString("world_clock_labels", "{oops").apply()
    assertEquals(listOf(WorldClock("Asia/Tokyo")), WorldClocks.load(context))
  }

  @Test fun removingAClockForgetsItsName() {
    WorldClocks.save(context, WorldClocks.remove(listOf(ny.copy(name = "Mum")), ny.zone))
    WorldClocks.save(context, WorldClocks.add(WorldClocks.load(context), ny.zone, "New York", exact))
    assertEquals(listOf("New York"), WorldClocks.load(context).map { it.label })
  }

  @Test fun addingACityKeepsTheNameThatWasPicked() {
    assertEquals(listOf(WorldClock("America/New_York", "Boston")), WorldClocks.add(emptyList(), "America/New_York", "Boston", exact))
    assertNull(WorldClocks.add(emptyList(), "America/New_York", "New York", exact).single().name)
    // One clock per zone: a second city there does not replace or duplicate it.
    assertEquals(listOf(ny), WorldClocks.add(listOf(ny), "America/New_York", "Boston", exact))
  }

  @Test fun anotherSpellingOfAChosenZoneIsNotASecondClock() {
    val icu = mapOf("Asia/Kolkata" to "Asia/Calcutta", "Asia/Calcutta" to "Asia/Calcutta", "Europe/Kiev" to "Europe/Kiev",
        "Asia/Tokyo" to "Asia/Tokyo")
    val same = { a: String, b: String -> sameZone(a, b, icu::get) }
    val saved = listOf(WorldClock("Asia/Calcutta", "Priya"))
    assertEquals(saved, WorldClocks.add(saved, "Asia/Kolkata", "Mumbai", same))
    assertEquals(2, WorldClocks.add(saved, "Asia/Tokyo", "Tokyo", same).size)
    // Renamed after the device's data was made, so the device has no canonical id for it.
    assertTrue(same("Europe/Kyiv", "Europe/Kiev"))
    assertTrue(!same("Europe/Kyiv", "Asia/Tokyo"))
  }

  @Test fun renamingTrimsAndAnEmptyNameGoesBackToTheCity() {
    fun rename(text: String) = WorldClocks.rename(listOf(ny, WorldClock("Asia/Tokyo")), ny.zone, text)
    assertEquals("Mum's house", rename("  Mum's \n house ").first().label)
    assertEquals("New York", rename("   ").first().label)
    assertNull(rename("New York").first().name)
    assertEquals(WorldClocks.MAX_NAME, rename("x".repeat(99)).first().label.length)
    assertEquals(WorldClock("Asia/Tokyo"), rename("Mum").last())
  }

  @Test fun aNameIsNeverCutInsideAnEmoji() {
    val name = WorldClocks.cleanName("x".repeat(WorldClocks.MAX_NAME - 1) + "\uD83C\uDFE0")!!
    assertTrue(!name.last().isHighSurrogate())
  }

  @Test fun theDifferenceFollowsEachPlacesOwnDaylightSaving() {
    val london = tz("Europe/London")
    val newYork = tz("America/New_York")
    // The US moved its clocks on 8 March 2026, the UK on 29 March: four hours apart in between.
    assertEquals("5 hours ahead", WorldClocks.difference(at("2026-01-15T12:00:00Z"), london, newYork))
    assertEquals("4 hours ahead", WorldClocks.difference(at("2026-03-15T12:00:00Z"), london, newYork))
    assertEquals("5 hours behind", WorldClocks.difference(at("2026-04-15T12:00:00Z"), newYork, london))
    assertEquals("1 hour ahead", WorldClocks.difference(at("2026-01-15T12:00:00Z"), tz("Europe/Paris"), london))
    assertEquals("5 h 30 min ahead", WorldClocks.difference(at("2026-01-15T12:00:00Z"), tz("Asia/Kolkata"), london))
    assertEquals("Same time as here", WorldClocks.difference(at("2026-01-15T12:00:00Z"), london, london))
  }

  @Test fun theDayIsTheOneOnTheClockThere() {
    val la = tz("America/Los_Angeles")
    assertEquals("Tomorrow", WorldClocks.day(at("2026-01-15T20:00:00Z"), tz("Asia/Tokyo"), la))
    assertEquals("Today", WorldClocks.day(at("2026-01-15T20:00:00Z"), tz("Europe/London"), la))
    assertEquals("Yesterday", WorldClocks.day(at("2026-01-15T02:00:00Z"), la, tz("Asia/Tokyo")))
    // 23:30 in London (summer time) is 00:30 in Paris.
    assertEquals("Tomorrow", WorldClocks.day(at("2026-07-01T22:30:00Z"), tz("Europe/Paris"), tz("Europe/London")))
  }

  @Test fun damagedNamesAreKeptWhenTheNextNameIsSaved() {
    val raw = "{\"America/New_York\":\"Mum\",\"Asia/Tokyo\":\"Ke"
    fun damage() = prefs.edit().putString("world_clock_zones", "America/New_York,Asia/Tokyo").putString("world_clock_labels", raw).apply()
    fun kept() = prefs.getString("world_clock_labels_damaged", null)
    damage()
    val clocks = WorldClocks.load(context)
    assertEquals(listOf("Mum", null), clocks.map { it.name })
    assertNull("Reading writes nothing", kept())
    Mockito.mockStatic(Log::class.java).use {
      WorldClocks.save(context, WorldClocks.rename(clocks, "Asia/Tokyo", "Ken"))
      assertEquals(listOf("Mum", "Ken"), WorldClocks.load(context).map { it.name })
      assertEquals(raw, kept())
      assertTrue("It goes after thirty days", "immortal_settings" to "world_clock_labels" in SavedRows.PLACES)

      WorldClocks.save(context, WorldClocks.remove(WorldClocks.load(context), "Asia/Tokyo"))
      assertNull("The name goes with its clock", kept())
      damage()
      WorldClocks.save(context, WorldClocks.rename(clocks, "America/New_York", "Dad"))
      assertNull("So does a replaced name", kept())
    }
  }
}
