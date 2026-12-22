/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.IOException
import java.io.InputStream
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** City and country search over the device's zones ([WorldClockDirectory]), and the online lookup. */
class WorldClockDirectoryTest {
  /** A small device: old and new spellings, a zone with no place, and one this build's ICU does not know. */
  private object Fake : WorldClockZoneData {
    private val canonical = mapOf("Asia/Kolkata" to "Asia/Calcutta", "US/Pacific" to "America/Los_Angeles",
        "Asia/Ho_Chi_Minh" to "Asia/Saigon", "Europe/Kyiv" to "Europe/Kiev")
    private val cities = mapOf("Asia/Calcutta" to "Kolkata", "Asia/Saigon" to "Ho Chi Minh City",
        "America/Sao_Paulo" to "São Paulo", "Atlantic/Stanley" to "Stanley", "Europe/Kiev" to "Kyiv")
    private val regions = mapOf("America/New_York" to "US", "America/Los_Angeles" to "US", "America/Adak" to "US",
        "Asia/Calcutta" to "IN", "Asia/Saigon" to "VN", "America/Sao_Paulo" to "BR", "Atlantic/Stanley" to "FK",
        "Europe/London" to "GB", "Asia/Tokyo" to "JP", "Europe/Kiev" to "UA", "Etc/UTC" to "001")
    private val names = mapOf("US" to "United States", "IN" to "India", "VN" to "Vietnam", "BR" to "Brazil",
        "FK" to "Falkland Islands", "GB" to "United Kingdom", "JP" to "Japan", "UA" to "Ukraine")
    override fun ids() = listOf("America/Adak", "America/New_York", "America/Los_Angeles", "US/Pacific", "Asia/Calcutta",
        "Asia/Kolkata", "Asia/Saigon", "Asia/Ho_Chi_Minh", "America/Sao_Paulo", "Atlantic/Stanley", "Europe/London",
        "Asia/Tokyo", "Europe/Kiev", "Etc/UTC", "EST", "SystemV/PST8", "Pacific/Brandnew")
    override fun canonical(id: String) = if (id == "Pacific/Brandnew") null else canonical[id] ?: id
    override fun city(id: String) = cities[id]
    override fun region(id: String) = regions[id]
    override fun countries(region: String) = listOfNotNull(names[region])
  }

  private val directory = WorldClockDirectory(Fake)
  private fun cities(query: String) = directory.search(query).map { it.city }

  @Test fun findsACityByTheStartOfItsName() {
    assertEquals("Tokyo", cities("tok").first())
    assertEquals("New York", cities("new y").first())
    assertEquals("New York", cities("york").first())
  }

  @Test fun accentsAndCaseDoNotMatter() {
    assertEquals("São Paulo", cities("SAO PAULO").first())
    assertEquals("São Paulo", cities("são").first())
  }

  @Test fun aCityWithoutItsOwnZoneIsFoundUnderItsOwnName() {
    val seattle = directory.search("seattle").single()
    assertEquals("Seattle" to "America/Los_Angeles", seattle.city to seattle.zone)
    assertEquals("United States", seattle.area)
    assertEquals("Asia/Kolkata", directory.search("mumbai").single().zone)
  }

  @Test fun aCountryListsItsZonesWithTheWellKnownOnesFirst() {
    val us = cities("united states")
    assertEquals(setOf("New York", "Los Angeles"), us.take(2).toSet())
    assertTrue("Adak" in us)
    assertEquals("Ho Chi Minh City", cities("vietnam").first())
    assertEquals("Stanley", cities("falkland").first())
    assertEquals("London", cities("uk").first())
  }

  @Test fun aCountryAfterTheCityNarrowsIt() {
    assertEquals(listOf("London"), cities("London, United Kingdom"))
    assertTrue(cities("London, Japan").isEmpty())
  }

  @Test fun oldSpellingsFindThePlaceOnceUnderItsCurrentName() {
    assertEquals(listOf("Kolkata"), cities("calcutta"))
    assertEquals("Asia/Kolkata", directory.search("kolkata").single().zone)
    assertEquals(listOf("Ho Chi Minh City"), cities("saigon"))
    assertEquals("Asia/Ho_Chi_Minh", directory.search("saigon").single().zone)
  }

  @Test fun zonesThatAreNotPlacesStayOut() {
    listOf("utc", "est", "systemv", "pst8", "pacific").forEach { assertTrue(it, cities(it).none { c -> c in setOf("UTC", "EST", "PST8", "Pacific") }) }
  }

  @Test fun aZoneTheNameDataDoesNotKnowIsStillFindable() {
    val place = directory.search("brandnew").single()
    assertEquals("Pacific/Brandnew", place.zone)
    assertEquals("", place.area)
  }

  @Test fun shortAndUnknownQueriesFindNothing() {
    listOf("", " ", "a", "!!", "zzzz").forEach { assertTrue(it, cities(it).isEmpty()) }
    assertTrue(WorldClockDirectory.canSearch("東"))
  }

  @Test fun spellingsOfOneZoneAreTheSameClock() {
    assertTrue(directory.sameClock("Asia/Calcutta", "Asia/Kolkata"))
    assertTrue(directory.sameClock("Not/Real", "Not/Real"))
    assertFalse(directory.sameClock("Asia/Tokyo", "Asia/Kolkata"))
  }

  @Test fun everyBuiltInCityPointsAtARealZone() {
    val real = TimeZone.getAvailableIDs().toSet()
    assertEquals(emptyList<String>(), WorldClockCities.byZone.keys.filterNot { it in real })
    val cities = WorldClockCities.byZone.values.flatten()
    assertEquals(cities.size, cities.toSet().size)
    assertTrue("only ${cities.size}", cities.size >= 150)
  }

  // --- online ---

  private val answer = """{"results":[
      {"name":"Portland","admin1":"Oregon","country":"United States","timezone":"America/Los_Angeles"},
      {"name":"Kyiv","country":"Ukraine","timezone":"Europe/Kyiv"},
      {"name":"Nowhere","country":"X","timezone":"Mars/Base"},{"name":"No zone"},{"timezone":"Asia/Tokyo"}]}"""

  @Test fun onlineAnswersBecomePlacesWithAZoneThisPortalKnows() {
    assertEquals(listOf(
        WorldClockPlace("Portland", "Oregon, United States", "America/Los_Angeles"),
        // Newer spelling than this Portal's tz data: Android would silently show GMT for it.
        WorldClockPlace("Kyiv", "Ukraine", "Europe/Kiev")), PlaceGeocoder.parse(answer) { WorldClockOnlineSearch.place(it, directory) })
  }

  @Test fun onlineSaysOfflineApartFromNotFound() {
    assertEquals(WorldClockOnlineSearch.Result.Unavailable, WorldClockOnlineSearch.search("x y", "en", directory) { null })
    assertEquals(WorldClockOnlineSearch.Result.Unavailable, WorldClockOnlineSearch.search("x y", "en", directory) { "<html>" })
    assertEquals(WorldClockOnlineSearch.Result.Found(emptyList()),
        WorldClockOnlineSearch.search("x y", "en", directory) { """{"generationtime_ms":1}""" })
  }

  @Test fun onlineEscapesTheQueryAndRetriesWithoutTheState() {
    val asked = mutableListOf<String>()
    val found = WorldClockOnlineSearch.search("Pórtland&x, Oregon", "en", directory) { url ->
      asked += url
      if ("%2C" in url) "{}" else answer
    }
    assertEquals(2, asked.size)
    assertTrue(asked[1], "name=P%C3%B3rtland%26x&" in asked[1])
    assertEquals("Portland", (found as WorldClockOnlineSearch.Result.Found).places.first().city)
  }

  @Test fun aHugeOrHostileOnlineReplyIsCutToSize() {
    val places = (1..500).joinToString(",") {
      """{"name":"$it${"x".repeat(5000)}","admin1":"${"y".repeat(5000)}","country":"Z","timezone":"Asia/Tokyo"}"""
    }
    val parsed = PlaceGeocoder.parse("""{"results":[$places]}""") { WorldClockOnlineSearch.place(it, directory) }
    assertEquals(PlaceGeocoder.MAX_RESULTS, parsed.size)
    assertTrue(parsed.all { it.city.length <= WorldClocks.MAX_NAME && it.area.length <= WorldClockOnlineSearch.MAX_AREA })
  }

  @Test fun aReplyBodyIsReadOnlyUpToItsLimit() = with(Http) {
    assertEquals(100, ByteArray(100).inputStream().readAtMost(100).size)
    assertThrows(IOException::class.java) { ByteArray(101).inputStream().readAtMost(100) }
    // Stops while reading: this stream never ends.
    val endless = object : InputStream() { override fun read() = 'x'.code }
    assertThrows(IOException::class.java) { endless.readAtMost(100_000) }
    Unit
  }

  @Test fun anUnknownZoneIsRefusedNotShownAsGmt() = assertNull(directory.deviceZone("Mars/Base"))
}
