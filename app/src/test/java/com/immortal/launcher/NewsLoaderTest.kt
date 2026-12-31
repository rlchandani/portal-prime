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
  ) {
    val clock = VirtualScheduler()
    private val dispatcher = clock.asCoroutineDispatcher()
    val scope = CoroutineScope(dispatcher)
    val shown = ArrayList<Shown>()
    val started = ArrayList<String>()
    val savedReads = ArrayList<String>()
    val failures = ArrayList<Exception>()
    var result: NewsByFeed? = null
    private var running = 0
    var mostAtOnce = 0

    private val loader = NewsLoader(
        saved = { url -> savedReads += url; saved[url] },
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
          if (url in failing) null else listOf(headline("new $url"))
        },
        onFailure = { failures += it },
        io = dispatcher)

    fun load(feeds: List<NewsConfig.Feed>, already: NewsByFeed = emptyMap()) = scope.launch {
      result = loader.load(feeds, already) { shown += Shown(clock.now, it) }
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

  @Test fun onlyWhenNoFeedGaveAnythingIsItReadAgainAfterAMinute() {
    fun wait(chosen: List<NewsConfig.Feed>, failing: Set<String>): Long {
      val rig = Rig(failing = failing)
      rig.load(chosen)
      rig.clock.advance(1_000)
      return newsRefreshMs(checkNotNull(rig.result))
    }
    assertEquals(60_000L, wait(feeds("a", "b"), failing = setOf("a", "b")))
    assertEquals(30 * 60_000L, wait(feeds("a", "b"), failing = setOf("a")))
    assertEquals(30 * 60_000L, wait(feeds("a", "b"), failing = emptySet()))
    assertEquals("none chosen", 30 * 60_000L, wait(emptyList(), failing = emptySet()))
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

    fun read(url: String) = reader.read(context, url)?.map { it.title }
  }

  @Test fun aWebPageDoesNotReplaceTheSavedHeadlines() {
    val site = Site(mapOf("a" to PAGE))
    HttpCache.put(site.context, NewsFeed.cacheKey("a"), rss("Old"), now = 1L)
    assertEquals(listOf("Old"), site.read("a"))
    assertEquals(listOf("a"), site.downloads)
    assertEquals(listOf(headline("Old")), NewsFeed.saved(site.context, "a"))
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
    const val PAGE = "<!DOCTYPE html><html><head><title>Sign in</title></head></html>"
    fun rss(title: String) = "<rss><channel><item><title>$title</title></item></channel></rss>"
    fun headline(title: String) = NewsFeed.Headline(title, null)
    fun feeds(vararg urls: String) = urls.mapIndexed { i, url -> NewsConfig.Feed(i.toLong(), "", url) }
    fun titles(feeds: List<NewsConfig.Feed>, news: NewsByFeed?) =
        newsLists(feeds, news.orEmpty()).orEmpty().flatten().map { it.title }
  }
}
