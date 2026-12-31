/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.immortal.launcher.memory.InterestWidgets
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The News card: when it asks again, and what it says about old headlines or none. */
class HomeNewsTest {
  private val home = HomeComposition()
  private val good = NewsConfig.Feed(1, "BBC", "good")
  private val bad = NewsConfig.Feed(2, "", "https://www.example.test/rss.xml")
  private val asked = mutableListOf<String>()
  private var failing = setOf<String>()
  private var online = true
  private var active by mutableStateOf(true)
  private var read = HomeNews()

  private val loader = NewsLoader(
      saved = { null },
      refresh = { url ->
        asked += url
        if (url in failing) null else NewsFeed.Copy(listOf(NewsFeed.Headline("new $url", null)), home.elapsed, fresh = true)
      },
      onFailure = { throw it },
      io = Dispatchers.Unconfined)

  private fun card(vararg feeds: NewsConfig.Feed, test: suspend (suspend () -> Unit) -> Unit) {
    val list = feeds.toList()
    home.run({
      CompositionLocalProvider(LocalApprovedLauncherPageActive provides active) {
        read = keptHomeNews(list, loader, online = { online })
      }
    }, test)
  }

  /** What is asked when Home is shown again at [minute]. */
  private suspend fun askedAt(minute: Long, settle: suspend () -> Unit): List<String> {
    active = false
    settle()
    asked.clear()
    home.elapsed = minute * MINUTE
    settle()
    assertTrue("a hidden page asks nothing", asked.isEmpty())
    active = true
    settle()
    return asked.toList()
  }

  // --- when ---

  @Test fun theStepsAreOneTwoFiveAndThenFifteenMinutes() {
    assertEquals(listOf(1L, 2L, 5L, 15L, 15L), (1..5).map { newsRetryMs(it) / MINUTE })
    val pace = NewsPace()
    assertTrue(pace.allDue(0L))
    assertEquals(MINUTE, pace.waitMs(all = true, missed = true, nowMs = 0L))
    assertEquals(2 * MINUTE, pace.waitMs(all = false, missed = true, nowMs = MINUTE))
    assertEquals("back again: the rest of the half hour", 27 * MINUTE, pace.waitMs(all = false, missed = false, nowMs = 3 * MINUTE))
    assertEquals("the steps start again", MINUTE, pace.waitMs(all = false, missed = true, nowMs = 4 * MINUTE))
    assertEquals("never past the next read of all", 30_000L, pace.waitMs(all = false, missed = true, nowMs = 29 * MINUTE + 30_000L))
    assertTrue(pace.allDue(30 * MINUTE))
  }

  @Test fun oneBadFeedIsAskedAloneAndTheOthersOnlyEveryHalfHour() {
    failing = setOf(bad.url)
    card(good, bad) { settle ->
      settle()
      assertEquals(listOf(good.url, bad.url), asked)
      assertEquals(listOf(bad.url), askedAt(1, settle))
      assertEquals("two minutes after that", emptyList<String>(), askedAt(2, settle))
      assertEquals(listOf(bad.url), askedAt(3, settle))
      failing = emptySet()
      assertEquals(listOf(bad.url), askedAt(8, settle))
      assertTrue(read.missed.isEmpty())
      assertEquals(emptyList<String>(), askedAt(29, settle))
      assertEquals(listOf(good.url, bad.url), askedAt(30, settle))
    }
  }

  @Test fun theNetworkComingBackAsksAtOnce() {
    failing = setOf(good.url)
    online = false
    card(good) { settle ->
      settle()
      assertEquals(emptyList<String>(), askedAt(0, settle))
      assertEquals("Can't reach the news", noNewsMessage(read))
      failing = emptySet()
      online = true
      assertEquals(listOf(good.url), askedAt(0, settle))
      assertEquals(listOf("new good"), read.news[good.url]?.map { it.title })
    }
  }

  @Test fun learnedTopicsComeBackWithTheNetworkToo() {
    val topic = InterestWidgets.Item(InterestWidgets.Kind.TOPIC, "chips", "Chips", fresh = false)
    val found = listOf(topic to listOf(InterestWidgets.Dated(NewsFeed.Headline("Chip", null), null)))
    var answer = listOf(topic to emptyList<InterestWidgets.Dated>())
    var shown: List<TopicNews>? = null
    val topics = listOf(topic)
    online = false
    home.run({
      CompositionLocalProvider(LocalApprovedLauncherPageActive provides active) {
        shown = keptTopicNews(topics, online = { online }) { asked += "topic"; answer }
      }
    }) { settle ->
      settle()
      assertEquals(emptyList<String>(), askedAt(0, settle))
      answer = found
      online = true
      assertEquals(listOf("topic"), askedAt(0, settle))
      assertEquals(found, shown)
      assertEquals(emptyList<String>(), askedAt(14, settle))
    }
  }

  // --- what it says ---

  private fun news(vararg missed: NewsConfig.Feed, empty: Set<String> = emptySet()) = HomeNews(
      listOf(good, bad).associate { it.url to if (it.url in empty) emptyList<NewsFeed.Headline>() else listOf(NewsFeed.Headline("T", null)) },
      mapOf(good.url to 20L, bad.url to 10L), missed.map { it.url }.toSet())

  private fun asOf(read: HomeNews, alone: Boolean = true) = newsAsOf(listOf(good, bad), read, alone) { "at $it" }

  @Test fun onlyOldHeadlinesHaveATime() {
    assertNull(asOf(news()))
    assertEquals("all: the oldest", NewsAsOf("From at 10", "From at 10"), asOf(news(good, bad)))
    assertEquals("some: by name", NewsAsOf("BBC from at 20", "1 feed from at 20"), asOf(news(good)))
    assertEquals("beside learned topics", NewsAsOf("BBC, example.test from at 10", "2 feeds from at 10"),
        asOf(news(good, bad), alone = false))
    assertNull("a failed feed without headlines has none to date", asOf(news(bad, empty = setOf(bad.url))))
    assertEquals("From earlier", asOf(news(good, bad).copy(readAtMs = emptyMap()))?.full)
  }

  @Test fun withoutHeadlinesItSaysWhetherItKnows() {
    assertEquals("No headlines", noNewsMessage(news()))
    assertEquals("Can't reach the news", noNewsMessage(news(bad)))
    assertEquals("only learned topics, and none answered", "Can't reach the news", noNewsMessage(HomeNews(), onlyTopics = true))
  }

  @Test fun yesterdaysTimeHasItsDay() {
    val utc = TimeZone.getTimeZone("UTC")
    val now = 1_798_675_200_000L // Thursday 31 December 2026, 00:00 UTC
    assertEquals("Wed 7:10 AM", readTime(now - 16 * 60 * MINUTE - 50 * MINUTE, now, false, utc, Locale.US))
    assertEquals("07:10", readTime(now + 7 * 60 * MINUTE + 10 * MINUTE, now + 8 * 60 * MINUTE, true, utc, Locale.US))
  }

  private companion object {
    const val MINUTE = 60_000L
  }
}
