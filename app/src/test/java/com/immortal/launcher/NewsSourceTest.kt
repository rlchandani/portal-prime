/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.memory.InterestWidgets
import com.immortal.launcher.settings.BoolSpec
import com.immortal.launcher.settings.NewsSourceSettings
import com.immortal.launcher.settings.SettingsPresentation
import com.immortal.launcher.settings.SettingsSyncCatalog
import com.immortal.launcher.settings.effectiveScope
import java.io.File
import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Source and age under headlines": the line under a headline on Home's News card, and its switch. */
class NewsSourceTest {
  private val now = Instant.parse("2026-11-23T15:00:00Z").toEpochMilli()

  private fun feed(name: String, url: String = "https://www.example.test/world/rss.xml?page=1") =
      NewsConfig.Feed(1, name, url)

  private fun headline(publishedMs: Long?, source: String? = "BBC") =
      NewsFeed.Headline("Title", null, publishedMs, source)

  // --- the date in the feed ---

  @Test fun everyHeadlineKeepsItsOwnDateAndOneWithoutHasNone() {
    val rss = NewsFeed.parse("""<rss><channel>
      <item><title>Dated</title><pubDate>Mon, 23 Nov 2026 13:00:00 GMT</pubDate></item>
      <item><title>Undated</title></item>
      <item><title>Unreadable</title><pubDate>soon</pubDate></item>
    </channel></rss>""")
    assertEquals(listOf("Dated", "Undated", "Unreadable"), rss.map { it.title })
    assertEquals(listOf(now - 2 * HOUR, null, null), rss.map { it.publishedMs })
    val atom = NewsFeed.parse(
        "<feed><entry><title>Atom</title><updated>2026-11-23T14:00:00Z</updated></entry></feed>")
    assertEquals(listOf(now - HOUR), atom.map { it.publishedMs })
  }

  @Test fun theFirstHeadlinesWithATitleAreKept() {
    val items = (1..12).joinToString("") { "<item><title>${if (it == 2) "" else "T$it"}</title></item>" }
    assertEquals(listOf("T1", "T3", "T4", "T5", "T6", "T7", "T8", "T9"),
        NewsFeed.parse("<rss>$items</rss>").map { it.title })
  }

  @Test fun aDateTooFarAwayCostsOnlyItsOwnAge() {
    val xml = "<feed><entry><title>Far</title><updated>+999999999-12-31T00:00:00Z</updated></entry>" +
        "<entry><title>Near</title><updated>2026-11-23T14:00:00Z</updated></entry></feed>"
    assertEquals(listOf("Far" to null, "Near" to now - HOUR), NewsFeed.parse(xml).map { it.title to it.publishedMs })
    assertEquals(now - HOUR, NewsFeed.newestPublishedMs(xml))
  }

  @Test fun theDateOfTheFeedAnEntryWasCopiedFromIsNotItsOwn() {
    val copied = "<source><id>x</id><updated>2026-11-20T00:00:00Z</updated></source>"
    val xml = "<feed><entry><title>Copied</title>$copied<updated>2026-11-23T14:00:00Z</updated></entry>" +
        "<entry><title>Undated</title>$copied</entry></feed>"
    assertEquals(listOf(now - HOUR, null), NewsFeed.parse(xml).map { it.publishedMs })
    val rss = "<rss><item><title>A</title><source url=\"https://example.test/a\"/>" +
        "<pubDate>Mon, 23 Nov 2026 13:00:00 GMT</pubDate></item></rss>"
    assertEquals(listOf(now - 2 * HOUR), NewsFeed.parse(rss).map { it.publishedMs })
  }

  // --- the source ---

  @Test fun theSourceIsTheFeedsNameElseItsSiteAndNeverMoreOfTheAddress() {
    assertEquals("BBC", NewsSource.name(feed(" BBC ")))
    assertEquals("example.test", NewsSource.name(feed("")))
    assertEquals("feeds.example.test", NewsSource.name(feed("", "https://someone@feeds.example.test:8443/x")))
    assertNull(NewsSource.name(feed("", "not an address")))
  }

  @Test fun onlyTheSwitchPutsTheSourceOnTheHeadlinesAndNeitherNumberNorOrderChanges() {
    val feeds = listOf(NewsConfig.Feed(1, "BBC", "a"), NewsConfig.Feed(2, "NPR", "b"))
    val news = mapOf("a" to listOf(headline(now, null), headline(null, null)), "b" to listOf(headline(now, null)))
    assertEquals(feeds.map { news[it.url] }, newsLists(feeds, news))
    val named = newsLists(feeds, news, named = true).orEmpty()
    assertEquals(listOf(listOf("BBC", "BBC"), listOf("NPR")), named.map { list -> list.map { it.source } })
    assertEquals(newsLists(feeds, news), named.map { list -> list.map { it.copy(source = null) } })
  }

  @Test fun besideLearnedTopicsTheHouseholdsHeadlinesKeepSourceAndDate() {
    val topic = InterestWidgets.Item(InterestWidgets.Kind.TOPIC, "chips", "Chips", fresh = false)
    val rows = InterestWidgets.news(listOf(listOf(headline(now - HOUR))),
        listOf(topic to listOf(InterestWidgets.Dated(NewsFeed.Headline("Topic", null), now))), maxRows = 5)
    assertEquals(listOf("Title", "Topic"), rows.map { it.headline.title })
    assertEquals("BBC" to now - HOUR, rows.first().headline.source to rows.first().headline.publishedMs)
  }

  // --- the age ---

  @Test fun theAgeFollowsTheSource() {
    assertEquals(" · now", NewsSource.age(headline(now), now))
    assertEquals(" · 25 min", NewsSource.age(headline(now - 25 * 60_000L), now))
    assertEquals(" · 2 h", NewsSource.age(headline(now - 2 * HOUR), now))
    assertEquals(" · 3 d", NewsSource.age(headline(now - 72 * HOUR), now))
    assertEquals("Without a source there is nothing to divide", "2 h", NewsSource.age(headline(now - 2 * HOUR, null), now))
  }

  @Test fun noDateOrAFutureOneIsNeverGuessed() {
    assertNull(NewsSource.age(headline(null), now))
    assertNull(NewsSource.age(headline(now + 1), now))
  }

  // --- both forms of the card ---

  @Test fun bothCardsUseTheSwitchAndKeepTheirRowCount() {
    val plain = body("HomeFeedWidgets.kt", "ImmortalNewsWidget")
    val learned = body("HomeInterestWidgets.kt", "LearnedNewsWidget")
    listOf(plain, learned).forEach { card ->
      assertTrue("val sourceTime = rememberNewsSourceTime()" in card)
      assertTrue("newsLists(feeds, news, named)" in card)
      assertTrue(", sourceTime, room) { openArticle(" in card)
    }
    assertTrue("rows.take(maxRows)" in plain)
    assertTrue("learned.orEmpty(), maxRows)" in learned)
  }

  @Test fun aRowDrawsItsSourceAndAgeWhenItIsGivenTheTime() {
    val row = body("NewsSource.kt", "NewsHeadlineRow")
    assertTrue("Off: the title alone, on: the line under it", "if (time != null) NewsSourceLine(headline, time)" in row)
    assertEquals("Nowhere else", 1, row.split("NewsSourceLine(").size - 1)
    val line = body("NewsSource.kt", "NewsSourceLine")
    assertTrue("NewsSource.age(headline, time.value)" in line)
    assertTrue("if (source != null) Text(source," in line)
    assertTrue("if (age != null) Text(age," in line)
  }

  @Test fun noTimerRunsWhileTheSwitchIsOff() {
    assertNull(NewsSource.tickMs(on = false))
    assertEquals(60_000L, NewsSource.tickMs(on = true))
    val time = body("NewsSource.kt", "rememberNewsSourceTime")
    assertTrue("Off ends before the timer",
        "produceHomeState(" in time.substringAfter("NewsSource.tickMs(on) ?: return null", ""))
    assertFalse("produceHomeState(" in time.substringBefore("NewsSource.tickMs(on) ?: return null"))
  }

  @Test fun learnedTopicsCountTheirAgeFromTheSameMinute() =
      assertTrue("InterestWidgets.age(row.publishedMs, sourceTime?.value ?: nowMs)" in
          body("HomeInterestWidgets.kt", "LearnedNewsWidget"))

  // --- the switch ---

  @Test fun itIsOffUntilSomebodyTurnsItOn() {
    val context = PrefsPortal().context
    assertFalse(NewsSourceConfig.load(context).enabled)
    assertEquals(setOf("enabled"), NewsSourceSettings.domain.apply(context, JSONObject().put("enabled", true)))
    assertTrue(NewsSourceConfig.load(context).enabled)
  }

  @Test fun theSwitchIsExperimentalOnThisPortalOnlyAndExplainsItself() {
    val spec = NewsSourceSettings.domain.specs.single() as BoolSpec<*>
    assertSame(FeatureRegistry.NEWS_SOURCE, spec.feature)
    assertEquals(FeatureStage.EXPERIMENTAL, FeatureRegistry.NEWS_SOURCE.stage)
    assertNull(FeatureRegistry.NEWS_SOURCE.evidenceVersion)
    assertFalse(spec.effectiveScope.synced)
    assertTrue("newssource.enabled" in SettingsSyncCatalog.NEVER_SYNC)
    assertEquals(SettingsPageIds.NEWS, settingsControlHome("newssource.enabled"))
    assertEquals(spec.help, SettingsPresentation.conciseHelp("newssource", spec.key, spec.help))
    assertTrue("Home reads it in its first frame", NewsSourceConfig.PREFS in StartupPrefsWarmup.FILES)
  }

  private fun body(file: String, function: String): String {
    val root = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
        .first { it.isDirectory }
    return File(root, file).readText().substringAfter("fun $function(", "").substringBefore("\n}\n")
  }

  private companion object {
    const val HOUR = 3_600_000L
  }
}
