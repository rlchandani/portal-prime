/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.net.HttpURLConnection
import java.net.URL
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** What a photo's location is turned into, and what leaves the Portal for it. */
class PhotoPlacesTest {
  private val asked = ArrayList<URL>()
  private var answer: (URL) -> HttpURLConnection = { reply(200, """{"city":"Paris","countryName":"France"}""") }
  private val places = PhotoPlaces(limit = 2) { url -> asked += url; answer(url) }

  @After fun guestsLeave() = GuestMode.set(GuestModeState.OFF)

  private fun reply(code: Int, body: String = "", location: String? = null): HttpURLConnection =
      Mockito.mock(HttpURLConnection::class.java).also {
        Mockito.`when`(it.responseCode).thenReturn(code)
        Mockito.`when`(it.inputStream).thenReturn(body.byteInputStream())
        Mockito.`when`(it.getHeaderField("Location")).thenReturn(location)
      }

  private fun name(lat: Double, lng: Double, allowed: () -> Boolean = { true }) = places.name(lat, lng, allowed)

  @Test fun onlyARoughLocationIsSent() {
    assertEquals("Paris, France", name(48.858370, 2.294481))
    assertEquals("https://api.bigdatacloud.net/data/reverse-geocode-client?latitude=48.86&longitude=2.29" +
        "&localityLanguage=en", asked.single().toString())
    name(-0.0012, -73.985130)
    assertEquals("latitude=0.00&longitude=-73.99&localityLanguage=en", asked.last().query)
  }

  @Test fun aRedirectGoesOnlyToTheOtherKnownHostOverHttps() {
    val next = "https://api-bdc.io/data/reverse-geocode-client?latitude=48.86&longitude=2.29&localityLanguage=en"
    answer = { if (it.host == "api-bdc.io") reply(200, """{"city":"Paris"}""") else reply(307, location = next) }
    assertEquals("Paris", name(48.8583, 2.2944))
    assertEquals(listOf("api.bigdatacloud.net", "api-bdc.io"), asked.map { it.host })
  }

  @Test fun everyOtherRedirectIsRefusedBeforeItIsOpened() {
    listOf("http://api-bdc.io/x", "https://example.com/x", "https://api-bdc.io.example.com/x", "https://api-bdc.io:8443/x",
        "https://user@api-bdc.io/x", "//example.com/x", "ftp://api-bdc.io/x", "https://", null).forEach { target ->
      asked.clear()
      answer = { reply(302, location = target) }
      assertNull("$target", name(48.8583, 2.2944))
      assertEquals("$target", 1, asked.size)
    }
  }

  @Test fun redirectsEnd() {
    answer = { reply(307, location = it.toString()) }
    assertNull(name(48.8583, 2.2944))
    assertEquals(4, asked.size)
  }

  @Test fun placesAreRememberedInABoundedMemoryAndFailuresAreRetried() {
    repeat(2) { name(48.8583, 2.2944) }
    name(48.8571, 2.2912) // the same square kilometre
    assertEquals(1, asked.size)
    answer = { reply(200, "{}") }
    repeat(2) { assertNull(name(10.0, 10.0)) }
    assertEquals("nothing there is remembered too", 2, asked.size)
    answer = { reply(500) }
    repeat(2) { assertNull(name(20.0, 20.0)) }
    assertEquals(4, asked.size)
    answer = { reply(200, """{"city":"Oslo"}""") }
    name(30.0, 30.0)
    name(48.8583, 2.2944)
    assertEquals("the oldest one made room", 6, asked.size)
  }

  @Test fun switchedOffNothingIsAskedNotEvenOfTheMemory() {
    name(48.8583, 2.2944)
    assertNull(name(48.8583, 2.2944) { false })
    assertNull(name(1.0, 1.0) { false })
    assertEquals(1, asked.size)
  }

  @Test fun switchedOffDuringALookupTheAnswerIsDropped() {
    var on = true
    answer = { on = false; reply(200, """{"city":"Paris"}""") }
    assertNull(name(48.8583, 2.2944) { on })
  }

  @Test fun nonsenseIsNotAPlace() {
    listOf(Double.NaN to 1.0, 1.0 to Double.POSITIVE_INFINITY, 91.0 to 1.0, 1.0 to 181.0, 0.0 to 0.0)
        .forEach { (lat, lng) -> assertNull(name(lat, lng)) }
    assertTrue(asked.isEmpty())
  }

  @Test fun anEndlessAnswerIsGivenUp() {
    answer = { reply(200, """{"city":"${"x".repeat(200_000)}"}""") }
    assertNull(name(48.8583, 2.2944))
  }

  @Test fun theSettingAndGuestModeBothDecide() {
    val on = ScreensaverTestPrefs().context
    val off = ScreensaverTestPrefs(mapOf("photo_place" to false)).context
    assertTrue("as before for everyone who had it", PhotoPlaces.allowed(on))
    assertFalse(PhotoPlaces.allowed(off))
    GuestMode.set(GuestModeState(active = true, untilMs = null))
    assertFalse(PhotoPlaces.allowed(on))
  }

  @Test fun aRunningFrameHearsOfBothChangesUntilItStops() {
    var heard = 0
    val stop = PhotoPlaces.observe { heard++ }
    ScreensaverConfig.setPhotoPlace(ScreensaverTestPrefs().context, false)
    GuestMode.set(GuestModeState(active = true, untilMs = null))
    assertEquals(2, heard)
    stop()
    GuestMode.set(GuestModeState.OFF)
    assertEquals(2, heard)
  }

  @Test fun theLocationIsReadOnlyWhenItMayBeShown() {
    val exif = Mockito.mock(androidx.exifinterface.media.ExifInterface::class.java)
    assertNull(PhotoCaption.read(exif, withPlace = false).lat)
    Mockito.verify(exif, Mockito.never()).latLong
  }
}
