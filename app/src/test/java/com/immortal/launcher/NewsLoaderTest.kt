/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** [NewsLoader] with a fake fetcher on a virtual clock: no network, no sleeping. */
class NewsLoaderTest {
  private data class Shown(val atMs: Long, val news: NewsByFeed)

  /** Feeds answer after [slowMs] (1 s unless given) with "new <url>"; [failing] ones give nothing. */
  private class Rig(
      private val saved: Map<String, List<NewsFeed.Headline>> = emptyMap(),
      private val slowMs: Map<String, Long> = emptyMap(),
      private val failing: Set<String> = emptySet(),
      private val throwing: Set<String> = emptySet(),
      private val blocking: Boolean = false,
      /** Not downloaded: these give their saved copy again. */
      private val offline: Set<String> = emptySet(),
  ) {
    val clock = VirtualScheduler()
    private val dispatcher = clock.asCoroutineDispatcher()
    val scope = CoroutineScope(dispatcher)
    val shown = ArrayList<Shown>()
    val started = ArrayList<String>()
    val savedReads = ArrayList<String>()
    val failures = ArrayList<Exception>()
    var result: NewsByFeed? = null
    var read: HomeNews? = null
    private var running = 0
    var mostAtOnce = 0

    private val loader = NewsLoader(
        saved = { url -> savedReads += url; saved[url]?.let { NewsFeed.Copy(it, SAVED_AT, fresh = false) } },
        refresh = { url ->
          started += url
          running++
          mostAtOnce = maxOf(mostAtOnce, running)
          try {
            val ms = slowMs[url] ?: 1_000L
            // A real read blocks its thread: cancelling can't cut it short.
            if (blocking) withContext(NonCancellable) { delay(ms) } else delay(ms)
          } finally {
            running--
          }
          if (url in throwing) throw IllegalStateException("broken")
          when (url) {
            in failing -> null
            in offline -> saved[url]?.let { NewsFeed.Copy(it, SAVED_AT, fresh = false) }
            else -> NewsFeed.Copy(listOf(headline("new $url")), clock.now, fresh = true)
          }
        },
        onFailure = { failures += it },
        io = dispatcher)

    fun load(feeds: List<NewsConfig.Feed>, already: NewsByFeed = emptyMap()) = load(feeds, HomeNews(already), all = true)

    fun load(feeds: List<NewsConfig.Feed>, already: HomeNews, all: Boolean) = scope.launch {
      val answer = loader.load(feeds, already, all) { shown += Shown(clock.now, it.news) }
      read = answer
      result = answer.news
    }.also { clock.runDue() }
  }

  @Test fun savedHeadlinesShowBeforeAnyFeedAnswers() {
    val rig = Rig(saved = mapOf("a" to listOf(headline("old a"))))
    rig.load(feeds("a", "b"))
    assertEquals(listOf(Shown(0, mapOf("a" to listOf(headline("old a"))))), rig.shown)
    rig.clock.advance(1_000)
    assertEquals(2, rig.shown.size)
    assertEquals(Shown(1_000, mapOf("a" to listOf(headline("new a")), "b" to listOf(headline("new b")))), rig.shown.last())
    assertEquals(rig.shown.last().news, rig.result)
  }

  @Test fun oneHangingFeedCostsItsOwnTimeOnlyAndNothingShowsInBetween() {
    val rig = Rig(slowMs = mapOf("a" to 20_000L))
    rig.load(feeds("a", "b", "c", "d", "e"))
    rig.clock.advance(19_999)
    assertEquals("Only the saved step so far", 1, rig.shown.size)
    assertNull(rig.result)
    rig.clock.advance(1)
    assertEquals(20_000L, rig.shown.last().atMs)
    assertEquals(2, rig.shown.size)
    assertEquals(5, rig.result?.size)
  }

  /** One failed feed is enough for a try after a minute, but that try is its own ([onlyFailedAndUnreadFeedsAreAskedAgain]). */
  @Test fun anyFeedWithoutNewHeadlinesIsReadAgainAfterAMinute() {
    fun wait(chosen: List<NewsConfig.Feed>, failing: Set<String> = emptySet(), offline: Set<String> = emptySet()): Long {
      val rig = Rig(saved = mapOf("a" to listOf(headline("old a"))), failing = failing, offline = offline)
      rig.load(chosen)
      rig.clock.advance(1_000)
      return NewsPace().waitMs(all = true, missed = checkNotNull(rig.read).missed.isNotEmpty(), nowMs = 0L)
    }
    assertEquals("nothing", 60_000L, wait(feeds("a", "b"), failing = setOf("a", "b")))
    assertEquals("mixed", 60_000L, wait(feeds("a", "b"), failing = setOf("b")))
    assertEquals("an old copy", 60_000L, wait(feeds("a"), offline = setOf("a")))
    assertEquals("new", 30 * 60_000L, wait(feeds("a", "b")))
    assertEquals("none chosen", 30 * 60_000L, wait(emptyList()))
  }

  @Test fun eachReadSaysWhetherItIsNewAnOldCopyOrNothing() {
    val rig = Rig(saved = mapOf("old" to listOf(headline("old"))), offline = setOf("old"), failing = setOf("none"))
    rig.load(feeds("new", "old", "none"))
    rig.clock.advance(1_000)
    assertEquals(HomeNews(
        news = mapOf("new" to listOf(headline("new new")), "old" to listOf(headline("old")), "none" to emptyList<NewsFeed.Headline>()),
        readAtMs = mapOf("old" to SAVED_AT, "new" to 1_000L), missed = setOf("old", "none")), rig.read)
  }

  @Test fun onlyFailedAndUnreadFeedsAreAskedAgain() {
    val rig = Rig()
    val before = HomeNews(mapOf("good" to listOf(headline("good")), "bad" to emptyList<NewsFeed.Headline>(), "gone" to emptyList<NewsFeed.Headline>()),
        mapOf("good" to 5L), missed = setOf("bad", "gone"))
    rig.load(feeds("good", "bad", "added"), before, all = false)
    rig.clock.advance(1_000)
    assertEquals(listOf("bad", "added"), rig.started)
    assertEquals(HomeNews(
        mapOf("good" to listOf(headline("good")), "bad" to listOf(headline("new bad")), "added" to listOf(headline("new added"))),
        mapOf("good" to 5L, "bad" to 1_000L, "added" to 1_000L)), rig.read)
  }

  @Test fun neverMoreThanThreeFeedsAtOnce() {
    val rig = Rig()
    rig.load(feeds("a", "b", "c", "d", "e", "f", "g"))
    assertEquals(listOf("a", "b", "c"), rig.started)
    rig.clock.advance(3_000)
    assertEquals(3, rig.mostAtOnce)
    assertEquals(7, rig.started.size)
    assertEquals("Seven feeds of 1 s in threes", 3_000L, rig.shown.last().atMs)
  }

  @Test fun theFeedOrderStaysWhateverAnswersFirst() {
    val rig = Rig(slowMs = mapOf("a" to 9_000L, "b" to 5_000L, "c" to 100L))
    val feeds = feeds("a", "b", "c")
    rig.load(feeds)
    rig.clock.advance(9_000)
    assertEquals(listOf("new a", "new b", "new c"), titles(feeds, rig.result))
  }

  @Test fun aFailedFeedKeepsItsSavedHeadlines() {
    val rig = Rig(saved = mapOf("a" to listOf(headline("old a")), "b" to listOf(headline("old b"))),
        failing = setOf("a"), throwing = setOf("b"))
    val feeds = feeds("a", "b", "c")
    rig.load(feeds)
    rig.clock.advance(1_000)
    assertEquals(listOf("old a", "old b", "new c"), titles(feeds, rig.result))
    assertEquals("A thrown failure is reported, not swallowed", listOf("broken"), rig.failures.map { it.message })
  }

  @Test fun aRefreshKeepsWhatIsShownAndDoesNotReadTheSavedCopyAgain() {
    val rig = Rig(saved = mapOf("a" to listOf(headline("older a"))), failing = setOf("a"))
    val already = mapOf("a" to listOf(headline("shown a")))
    rig.load(feeds("a"), already)
    rig.clock.advance(1_000)
    assertTrue(rig.savedReads.isEmpty())
    assertEquals(listOf(already, already), rig.shown.map { it.news })
  }

  @Test fun nothingSavedIsLoadingThenNoHeadlinesAndARetryDoesNotGoBackToLoading() {
    val rig = Rig(failing = setOf("a"))
    val feeds = feeds("a")
    rig.load(feeds)
    assertNull("Loading", newsLists(feeds, rig.shown.single().news))
    rig.clock.advance(1_000)
    val failed = rig.result.orEmpty()
    assertEquals("No headlines", listOf(emptyList<NewsFeed.Headline>()), newsLists(feeds, failed))
    rig.load(feeds, failed)
    assertEquals("Still No headlines", listOf(emptyList<NewsFeed.Headline>()), newsLists(feeds, rig.shown.last().news))
  }

  @Test fun cancellingStopsWaitingFeedsAndShowsNothingMore() {
    val rig = Rig()
    val job = rig.load(feeds("a", "b", "c", "d", "e"))
    rig.clock.advance(500)
    job.cancel()
    rig.clock.runDue()
    assertTrue(job.isCompleted)
    rig.clock.advance(60_000)
    assertEquals(3, rig.started.size)
    assertEquals(1, rig.shown.size)
    assertNull(rig.result)
    assertEquals("Cancelling is not a failure", emptyList<Exception>(), rig.failures)
  }

  @Test fun aReadThatCannotBeCutShortEndsQuietlyAfterCancelling() {
    val rig = Rig(blocking = true)
    val job = rig.load(feeds("a", "b", "c", "d", "e"))
    rig.clock.advance(500)
    job.cancel()
    rig.clock.runDue()
    assertFalse("Home waits for running reads, so it never doubles them", job.isCompleted)
    rig.clock.advance(60_000)
    assertTrue(job.isCompleted)
    assertEquals(3, rig.started.size)
    assertEquals(1, rig.shown.size)
    assertTrue(rig.failures.isEmpty())
  }

  @Test fun aRemovedFeedLeavesAtOnceAndANewOneDoesNotHideTheRest() {
    val news = mapOf("a" to listOf(headline("A")), "b" to listOf(headline("B")))
    assertEquals(listOf("B"), titles(feeds("b"), news))
    assertEquals(listOf("A", "B"), titles(feeds("a", "new", "b"), news))
    assertNull("Only an unread feed left: loading", newsLists(feeds("new"), news))
    assertEquals(emptyList<List<NewsFeed.Headline>>(), newsLists(emptyList(), news))

    val rig = Rig()
    rig.load(feeds("b"), news)
    assertEquals(setOf("b"), rig.shown.single().news.keys)
  }

  @Test fun theSameAddressTwiceIsReadOnce() {
    val rig = Rig()
    val feeds = feeds("a", "a")
    rig.load(feeds)
    rig.clock.advance(1_000)
    assertEquals(listOf("a"), rig.started)
    assertEquals(listOf("new a", "new a"), titles(feeds, rig.result))
  }

  @Test fun aWebPageInsteadOfAFeedIsAFailureButAnEmptyFeedIsNot() {
    assertFalse(NewsFeed.looksLikeFeed("<!DOCTYPE html><html><head><title>Sign in</title></head></html>"))
    assertFalse(NewsFeed.looksLikeFeed(""))
    assertTrue(NewsFeed.looksLikeFeed("<?xml version=\"1.0\"?><rss><channel></channel></rss>"))
    assertTrue(NewsFeed.looksLikeFeed("<feed xmlns=\"http://www.w3.org/2005/Atom\"></feed>"))
    assertTrue("Readable without its root", NewsFeed.looksLikeFeed("<item><title>One</title></item>"))
  }

  @Test fun onlyTheRootElementMakesAFeed() {
    listOf(
        "\uFEFF<?xml version=\"1.0\"?>\n<!-- made by <html> -->\n<rss version=\"2.0\"/>",
        "<!DOCTYPE rss [<!ENTITY nbsp \"&#160;\">]><rss></rss>",
        "<!DOCTYPE rdf:RDF PUBLIC \"x\" \"y\">\n<rdf:RDF></rdf:RDF>",
        "<r:RDF></r:RDF>", "<atom:feed></atom:feed>", "<RSS></RSS>",
    ).forEach { assertTrue(it, NewsFeed.looksLikeFeed(it)) }
    listOf(
        "<feedback></feedback>",
        "<html><script>var a = \"<rss>\"</script></html>",
        "<!DOCTYPE html><html><feed></feed></html>",
        "<!-- <rss> --><html></html>",
        "<!-- <rss>", "<?xml", "<!DOCTYPE rss", "<", "rss",
    ).forEach { assertFalse(it, NewsFeed.looksLikeFeed(it)) }
  }

  private val folders = ArrayList<File>()

  @After fun removeFolders() = folders.forEach { it.deleteRecursively() }

  /** A [NewsFeedReader] on a real [HttpCache] in a folder of its own; [answers] is what each address sends. */
  private inner class Site(var answers: Map<String, String?>) {
    // Made first: it stubs a mock of its own, which can't happen inside another stubbing.
    private val prefs = ScreensaverTestPrefs()
    private val folder = Files.createTempDirectory("news-loader-test").toFile().also { folders += it }
    val context: Context = mock(Context::class.java).also {
      `when`(it.getSharedPreferences(anyString(), anyInt())).thenReturn(prefs)
      `when`(it.noBackupFilesDir).thenReturn(folder)
    }
    val downloads = ArrayList<String>()
    var elapsed = 5_000L
    var refusals = 0
    private val reader = NewsFeedReader(
        download = { url -> downloads += url; answers[url] },
        elapsedMs = { elapsed },
        onRefused = { refusals++ },
        ttlMs = TTL)

    fun copy(url: String) = reader.read(context, url)
    fun read(url: String) = copy(url)?.headlines?.map { it.title }
  }

  @Test fun aWebPageDoesNotReplaceTheSavedHeadlines() {
    val site = Site(mapOf("a" to PAGE))
    HttpCache.put(site.context, NewsFeed.cacheKey("a"), rss("Old"), now = 1L)
    assertEquals(listOf("Old"), site.read("a"))
    assertEquals(listOf("a"), site.downloads)
    assertEquals(NewsFeed.Copy(listOf(headline("Old")), 1L, fresh = false), NewsFeed.saved(site.context, "a"))
  }

  @Test fun aCopyIsOldOnlyAfterAFailedDownload() {
    val site = Site(mapOf("a" to rss("New"), "down" to null))
    val wall = System.currentTimeMillis()
    HttpCache.put(site.context, NewsFeed.cacheKey("a"), rss("Young"), now = wall)
    assertEquals("still young: no download needed", true, site.copy("a")?.fresh)
    assertTrue(site.downloads.isEmpty())
    HttpCache.put(site.context, NewsFeed.cacheKey("a"), rss("Old"), now = wall - 2 * TTL)
    assertEquals(listOf("New") to true, site.copy("a")?.let { copy -> copy.headlines.map { it.title } to copy.fresh })
    HttpCache.put(site.context, NewsFeed.cacheKey("down"), rss("Old"), now = 7L)
    assertEquals(NewsFeed.Copy(listOf(headline("Old")), 7L, fresh = false), site.copy("down"))
  }

  /** After a power cut the clock can be hours behind; the copy from before it must not count as just downloaded. */
  @Test fun aCopyFromAheadOfTheClockIsDownloadedAgain() {
    val site = Site(mapOf("a" to rss("New")))
    HttpCache.put(site.context, NewsFeed.cacheKey("a"), rss("Before"), now = System.currentTimeMillis() + 10 * TTL)
    assertEquals(listOf("New"), site.read("a"))
  }

  @Test fun aRefusedPageIsNotDownloadedAgainUntilItsTimeIsOver() {
    val site = Site(mapOf("a" to PAGE))
    assertNull(site.read("a"))
    site.elapsed += TTL - 1
    assertNull(site.read("a"))
    assertEquals(1, site.downloads.size)
    assertEquals("Logged once per page", 1, site.refusals)
    site.answers = mapOf("a" to rss("Real"))
    site.elapsed += 1
    assertEquals(listOf("Real"), site.read("a"))
    assertEquals(2, site.downloads.size)
  }

  @Test fun anotherAddressDoesNotInheritARefusalAndAFailedDownloadIsNotOne() {
    val site = Site(mapOf("a" to PAGE, "b" to rss("B"), "down" to null))
    site.read("a")
    assertEquals(listOf("B"), site.read("b"))
    site.read("down")
    site.read("down")
    assertEquals(listOf("a", "b", "down", "down"), site.downloads)
    assertEquals(1, site.refusals)
  }

  @Test fun onlyTheLatestRefusalsAreRemembered() {
    val urls = (0..NewsFeedReader.MAX_REFUSED).map { "u$it" }
    val site = Site(urls.associateWith { PAGE })
    urls.forEach { site.read(it) }
    site.downloads.clear()
    site.read(urls.last())
    site.read(urls[1])
    assertEquals(emptyList<String>(), site.downloads)
    site.read(urls.first())
    assertEquals(listOf(urls.first()), site.downloads)
  }

  private companion object {
    const val TTL = 900_000L
    const val SAVED_AT = 77L
    const val PAGE = "<!DOCTYPE html><html><head><title>Sign in</title></head></html>"
    fun rss(title: String) = "<rss><channel><item><title>$title</title></item></channel></rss>"
    fun headline(title: String) = NewsFeed.Headline(title, null)
    fun feeds(vararg urls: String) = urls.mapIndexed { i, url -> NewsConfig.Feed(i.toLong(), "", url) }
    fun titles(feeds: List<NewsConfig.Feed>, news: NewsByFeed?) =
        newsLists(feeds, news.orEmpty()).orEmpty().flatten().map { it.title }
  }
}
