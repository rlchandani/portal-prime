/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.settings.SettingsDomains
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The feed link carries a private key: remotes see a hint, and sending the hint back changes nothing. */
class CalendarUrlMaskTest {
  private val url = "https://calendar.google.com/calendar/ical/home%40example.com/private-synthetic/basic.ics"
  private val domain = SettingsDomains.calendar

  private fun urlControl(schema: JSONObject): JSONObject {
    val controls = schema.getJSONArray("controls")
    return (0 until controls.length()).map(controls::getJSONObject).single { it.getString("key") == "url" }
  }
  private fun hint(p: ScreensaverTestPrefs) = urlControl(domain.schemaJson(p.context)).getString("value")

  @Test fun theSchemaShowsAHintInsteadOfTheLink() {
    val p = ScreensaverTestPrefs(mapOf("calendar_url" to url))
    for (schema in listOf(domain.schemaJson(p.context), domain.schemaJson(p.context, includeInactive = true))) {
      assertFalse(schema.toString().contains("private-synthetic"))
      assertFalse(schema.toString().contains("home%40example.com"))
      val control = urlControl(schema)
      assertTrue(control.getString("value").startsWith("calendar.google.com/"))
      assertTrue(control.getBoolean("masked"))
      assertFalse(control.getBoolean("secret"))
    }
    assertEquals("", hint(ScreensaverTestPrefs()))
  }

  @Test fun aHintIsNeverItselfASaveableLink() {
    listOf(url, "webcal://p01-caldav.icloud.com/published/2/x", "https://user:pw@example.com/a.ics?key=1", "not a url")
        .forEach { saved ->
          val hint = hint(ScreensaverTestPrefs(mapOf("calendar_url" to saved)))
          assertTrue(hint.isNotBlank())
          assertFalse(hint, CalendarFeed.isSupported(hint))
          assertFalse(hint, hint.contains("pw") || hint.contains("key=") || hint.contains("published"))
        }
  }

  /** Accepted, so a client that checks `applied` sees success, but nothing is written. */
  @Test fun anUnchangedFormKeepsTheRealLink() {
    val p = ScreensaverTestPrefs(mapOf("calendar_url" to url))
    val hint = hint(p)
    assertEquals(setOf("url"), domain.apply(p.context, JSONObject().put("url", " $hint ")))
    assertEquals(0, p.writeCount)
    assertEquals(url, ScreensaverConfig.load(p.context).calendarUrl)
    assertEquals(setOf("url", "range"), domain.apply(p.context,
        JSONObject().put("url", hint).put("range", CalendarFeed.RANGE_WEEK)))
    assertEquals(url, ScreensaverConfig.load(p.context).calendarUrl)
    assertEquals(CalendarFeed.RANGE_WEEK, ScreensaverConfig.load(p.context).calendarRange)
  }

  @Test fun aHintFromAnotherPortalIsRefused() {
    val hint = hint(ScreensaverTestPrefs(mapOf("calendar_url" to url)))
    for (saved in listOf(null, "https://example.com/other.ics")) {
      val p = ScreensaverTestPrefs(mapOf("calendar_url" to saved))
      assertTrue(domain.apply(p.context, JSONObject().put("url", hint)).isEmpty())
      assertEquals(saved, ScreensaverConfig.load(p.context).calendarUrl)
      assertEquals(0, p.writeCount)
    }
  }

  /** The phone page and older pages on other Portals compare the reply with what they sent. */
  @Test fun savingANewLinkIsConfirmedOnlyToTheClientThatSentIt() {
    val p = ScreensaverTestPrefs(mapOf("calendar_url" to "https://example.com/old.ics"))
    val sent = JSONObject().put("url", url)
    assertEquals(setOf("url"), domain.apply(p.context, sent))
    assertEquals(url, urlControl(domain.schemaJsonAfterWrite(p.context, sent)).getString("value"))
    for (other in listOf(JSONObject(), JSONObject().put("url", "https://example.com/guess.ics"), JSONObject().put("url", "")))
      assertFalse(domain.schemaJsonAfterWrite(p.context, other).toString().contains("private-synthetic"))
  }

  @Test fun theSourcesPageIsMaskedAndTheOperatorApiIsNot() {
    val s = ScreensaverConfig.Settings(calendarUrl = url)
    assertFalse(FleetCalendar.remoteJson(s).toString().contains("private-synthetic"))
    assertTrue(FleetCalendar.remoteJson(s).getBoolean("hasLink"))
    assertEquals(url, FleetCalendar.remoteJson(s, " $url ").getString("url"))
    assertFalse(FleetCalendar.remoteJson(s, "https://example.com/guess.ics").toString().contains("private-synthetic"))
    assertEquals("", FleetCalendar.remoteJson(ScreensaverConfig.Settings()).getString("url"))
    assertEquals(url, FleetCalendar.toJson(s).getString("url"))
  }

  @Test fun aBlankStillClearsTheLink() {
    val p = ScreensaverTestPrefs(mapOf("calendar_url" to url))
    assertEquals(setOf("url"), domain.apply(p.context, JSONObject().put("url", "")))
    assertFalse(p.contains("calendar_url"))
  }

  @Test fun aHintMadeToLookLikeAnAddressIsRefused() {
    val real = "https://calendar.google.com/calendar/ical/a/private-b/basic.ics"
    org.junit.Assert.assertTrue(CalendarFeed.isSupported(real))
    org.junit.Assert.assertFalse(CalendarFeed.isSupported("https://" + CalendarFeed.hint(real)))
  }
}
