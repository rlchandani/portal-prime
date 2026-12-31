/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

class MusicSuggestTest {
  private fun id(n: Int) = "vid" + n.toString().padStart(8, '0')
  private fun track(n: Int, title: String, artist: String = "") = YtTrack(id(n), title, artist, "https://t/$n")
  private fun played(n: Int, title: String, artist: String, at: Long) =
      MusicPlay(id(n), title, artist, "", at, "Kitchen")
  private fun texts(q: String, sources: MusicSuggestSources) = MusicSuggest.suggest(q, sources).map { it.text }

  @Test fun normalizeFoldsCaseAccentsAndSpaces() {
    assertEquals("beyonce knowles", MusicSuggest.normalize("  Beyoncé   KNOWLES "))
    assertEquals("sigur ros", MusicSuggest.normalize("Sigur Rós"))
  }

  @Test fun emptyQuerySuggestsNothing() {
    assertTrue(MusicSuggest.suggest("  ", MusicSuggestSources(artists = listOf("Adele"))).isEmpty())
  }

  @Test fun oneCharacterIsEnough() {
    assertEquals(listOf("Adele"), texts("a", MusicSuggestSources(artists = listOf("Adele", "Muse"))))
  }

  @Test fun diacriticInsensitiveBothWays() {
    val sources = MusicSuggestSources(artists = listOf("Beyoncé", "Sigur Ros"))
    assertEquals(listOf("Beyoncé"), texts("beyonce", sources))
    assertEquals(listOf("Sigur Ros"), texts("sigur rós", sources))
  }

  /** Built anew each time, as the library's cache does at every letter. */
  private fun accented(extra: List<YtTrack> = emptyList()) = MusicSuggestSources(
      searches = listOf(MusicRecentSearch("Déjà vu", 4)),
      history = listOf(played(1, "Désolé", "Zoë", 3), played(2, "Hello", "ZOE", 2)),
      liked = listOf(track(3, "Dés Vu")) + extra, artists = listOf("Désirée"))

  @Test fun theTextIsCleanedOnceWhileTheSourcesStayEqual() {
    var cleaned = 0
    val kept = MusicSuggest.Kept { cleaned++; MusicSuggest.normalize(it) }
    kept.suggest("d", accented())
    val once = cleaned
    assertTrue(once > 0)
    kept.suggest("de", accented())
    kept.suggest("des", accented())
    assertEquals(once, cleaned)
  }

  @Test fun theSearchItselfUsesTheKeptText() {
    fun last(): Any? {
      val kept = MusicSuggest::class.java.getDeclaredField("kept").apply { isAccessible = true }.get(MusicSuggest)
      return MusicSuggest.Kept::class.java.getDeclaredField("last").apply { isAccessible = true }.get(kept)
    }
    MusicSuggest.suggest("d", accented())
    val once = last()
    MusicSuggest.suggest("de", accented())
    assertTrue(once != null && once === last())
  }

  @Test fun aNewSongIsFoundAtTheNextLetterAndARemovedOneIsGone() {
    val kept = MusicSuggest.Kept()
    assertTrue(kept.suggest("nou", accented()).isEmpty())
    assertEquals(listOf("Nouveau"), kept.suggest("nou", accented(listOf(track(9, "Nouveau")))).map { it.text })
    assertTrue(kept.suggest("nou", accented()).isEmpty())
  }

  @Test fun keptTextGivesTheSameAnswers() {
    val kept = MusicSuggest.Kept()
    for (q in listOf("d", "dé", "des", "vu", "zoe", "o", "", "zzz"))
      assertEquals(q, MusicSuggest.Kept().suggest(q, accented()), kept.suggest(q, accented()))
    assertEquals(listOf("Déjà vu", "Désolé", "Dés Vu", "Désirée"), kept.suggest("de", accented()).map { it.text })
    assertEquals("One artist, spelled as last played", listOf("Zoë"), kept.suggest("zoe", accented()).map { it.text })
  }

  @Test fun prefixBeatsWordStartBeatsContains() {
    val sources = MusicSuggestSources(liked = listOf(
        track(1, "Glory Hallelujah"), track(2, "Hallelujah"), track(3, "The Hall of Fame"), track(4, "Ohallo")))
    // Word starts keep their source order (both are liked songs, no dates).
    assertEquals(listOf("Hallelujah", "Glory Hallelujah", "The Hall of Fame", "Ohallo"), texts("hall", sources))
  }

  @Test fun wordStartAfterPunctuation() {
    assertEquals(listOf("Don't Stop (Remix)"), texts("remix", MusicSuggestSources(liked = listOf(track(1, "Don't Stop (Remix)")))))
  }

  @Test fun recentBeatsOlderWithinATier() {
    val sources = MusicSuggestSources(
        searches = listOf(MusicRecentSearch("queen live", 100)),
        history = listOf(played(1, "Queen of Hearts", "Juice", 300), played(2, "Queens", "Band", 200)),
        liked = listOf(track(3, "Queen Bee")),
        artists = listOf("Queen"))
    assertEquals(listOf("Queen of Hearts", "Queens", "queen live", "Queen Bee", "Queen"), texts("queen", sources))
  }

  @Test fun kindsCarryWhatATapNeeds() {
    val sources = MusicSuggestSources(searches = listOf(MusicRecentSearch("abba", 1)),
        liked = listOf(track(1, "Abba Medley", "Abba Tribute")), artists = listOf("Abbey Road"))
    val result = MusicSuggest.suggest("abb", sources)
    val song = result.single { it.kind == MusicSuggestionKind.SONG }
    assertEquals(id(1), song.videoId)
    assertEquals("Abba Tribute", song.artist)
    assertEquals("https://t/1", song.thumb)
    assertEquals(MusicSuggestionKind.SEARCH, result.first { it.text == "abba" }.kind)
    assertEquals(MusicSuggestionKind.ARTIST, result.first { it.text == "Abbey Road" }.kind)
  }

  @Test fun historyArtistsBecomeArtistSuggestions() {
    val sources = MusicSuggestSources(history = listOf(played(1, "Hello", "Adele", 5)))
    assertEquals(listOf(MusicSuggestionKind.ARTIST), MusicSuggest.suggest("adele", sources).map { it.kind })
  }

  @Test fun dedupesSongsByVideoAndWordsAcrossSearchAndArtist() {
    val sources = MusicSuggestSources(
        searches = listOf(MusicRecentSearch("Adele", 10)),
        history = listOf(played(1, "Hello", "Adele", 5), played(1, "Hello", "Adele", 1)),
        liked = listOf(track(1, "Hello")),
        artists = listOf("ADELE"))
    assertEquals(listOf("Adele"), texts("ade", sources))
    assertEquals(1, MusicSuggest.suggest("hel", sources).size)
  }

  @Test fun capsAtEight() {
    val sources = MusicSuggestSources(liked = (1..20).map { track(it, "Song $it") })
    assertEquals(MusicSuggest.MAX_SUGGESTIONS, MusicSuggest.suggest("song", sources).size)
  }

  private val tenSongs = MusicSuggestSources(liked = (1..10).map { track(it, "Song $it") })

  /** What the page shows, in order, while [query] is typed and stays in the field. */
  private fun shownFor(query: String?, sources: MusicSuggestSources, completions: List<String>) = runBlocking {
    val shown = mutableListOf<List<MusicSuggestion>>()
    MusicSuggest.follow(query, { query }, own = { MusicSuggest.suggest(it, sources) },
        all = { _, own -> MusicSuggest.withCompletions(own, completions) }, show = { shown += it })
    shown.toList()
  }

  @Test fun ownSongsShowBeforeYouTubeAnswers() = runBlocking {
    val shown = mutableListOf<List<String>>()
    MusicSuggest.follow("song", { "song" }, own = { MusicSuggest.suggest(it, tenSongs) },
        all = { _, own ->
          // YouTube hasn't answered yet: the own songs must already be on the page.
          assertEquals(listOf(listOf("Song 1", "Song 2", "Song 3", "Song 4")), shown)
          MusicSuggest.withCompletions(own, listOf("song lyrics"))
        }, show = { rows -> shown += rows.map { it.text } })
    assertEquals(listOf("Song 1", "Song 2", "Song 3", "Song 4", "song lyrics"), shown.last())
    assertEquals(2, shown.size)
  }

  @Test fun noRowMovesWhenYouTubesRowsCome() {
    for (completions in listOf(emptyList(), listOf("song 1", "song lyrics"), (1..8).map { "song number $it" })) {
      val shown = shownFor("song", tenSongs, completions)
      assertEquals(2, shown.size)
      assertEquals(MusicSuggest.MAX_LOCAL_WITH_COMPLETIONS, shown.first().size)
      assertEquals(shown.first(), shown.last().take(shown.first().size))
    }
  }

  @Test fun withoutYouTubeUpToEightOwnSongsShow() {
    assertEquals((1..8).map { "Song $it" }, shownFor("song", tenSongs, emptyList()).last().map { it.text })
  }

  @Test fun noOwnSongsKeepsTheOldRowsUntilYouTubeAnswers() {
    assertEquals(listOf(listOf("zebra song")), shownFor("zebra", tenSongs, listOf("zebra song")).map { rows -> rows.map { it.text } })
    assertEquals("Nothing anywhere: the old rows go", listOf(emptyList<MusicSuggestion>()), shownFor("zebra", tenSongs, emptyList()))
  }

  @Test fun anAnswerForOlderTextIsThrownAway() = runBlocking {
    var typed = "song"
    val shown = mutableListOf<List<MusicSuggestion>>()
    MusicSuggest.follow("song", { typed }, own = { MusicSuggest.suggest(it, tenSongs) },
        all = { _, own -> typed = "songs"; MusicSuggest.withCompletions(own, listOf("song lyrics")) }, show = { shown += it })
    assertEquals("Only the own songs, shown while it was still the text", 1, shown.size)

    typed = "song"
    shown.clear()
    var asked = false
    MusicSuggest.follow("song", { typed }, own = { typed = "songs"; MusicSuggest.suggest(it, tenSongs) },
        all = { _, own -> asked = true; own }, show = { shown += it })
    assertTrue(shown.isEmpty())
    assertEquals("YouTube isn't asked about older text", false, asked)
  }

  @Test fun theNextLetterStopsTheWaitForYouTube() = runBlocking {
    val asked = CompletableDeferred<Unit>()
    val shown = mutableListOf<List<MusicSuggestion>>()
    val job = launch {
      MusicSuggest.follow("song", { "song" }, own = { MusicSuggest.suggest(it, tenSongs) },
          all = { _, _ -> asked.complete(Unit); CompletableDeferred<List<MusicSuggestion>>().await() }, show = { shown += it })
    }
    asked.await()
    job.cancelAndJoin()
    assertEquals(1, shown.size)
  }

  @Test fun anEmptiedFieldForgetsTheOldRows() {
    assertEquals(listOf(emptyList<MusicSuggestion>()), shownFor(null, tenSongs, listOf("song lyrics")))
  }

  @Test fun recentSearchesKeepTwentyNewestFirstAndUnique() {
    val many = (1..25).fold(emptyList<MusicRecentSearch>()) { acc, n -> MusicRecentSearches.with(acc, "query $n", n.toLong()) }
    assertEquals(MusicRecentSearches.MAX_ENTRIES, many.size)
    assertEquals("query 25", many.first().query)
    val again = MusicRecentSearches.with(many, "  QUERY   10 ", 99)
    assertEquals(MusicRecentSearch("QUERY 10", 99), again.first())
    assertEquals(1, again.count { it.query.equals("query 10", ignoreCase = true) })
    assertEquals(many, MusicRecentSearches.with(many, "x", 100))
  }

  @Test fun recentSearchesRoundTripAndTolerateJunk() {
    val recent = listOf(MusicRecentSearch("adele", 2), MusicRecentSearch("abba", 1))
    assertEquals(recent, MusicRecentSearches.decode(MusicRecentSearches.encode(recent)))
    assertTrue(MusicRecentSearches.decode("{").isEmpty())
    assertEquals(1, MusicRecentSearches.decode("""[{"q":""},{"q":"ok","at":3},7]""").size)
  }

  @Test fun aDamagedSearchCostsOnlyItselfAndTheTextIsKeptUntilTheyAreCleared() {
    fun restart() = MusicLocalSearch::class.java.getDeclaredField("cache").apply { isAccessible = true }.set(MusicLocalSearch, null)
    val portal = PrefsPortal()
    val prefs = portal.prefs("music_recent_searches")
    val raw = "[{\"q\":\"secret song\",\"at\":3},7,{\"q\":\"jazz\",\"at\":2},{\"q\":\"ro"
    prefs.edit().putString("searches_v1", raw).apply()
    restart()
    try {
      Mockito.mockStatic(Log::class.java).use {
        MusicLocalSearch.remember(portal.context, "blues")
        restart()
        assertEquals(listOf("blues", "secret song", "jazz"), MusicLocalSearch.recent(portal.context).map { it.query })
        assertEquals(raw, prefs.getString("searches_v1_damaged", null))
        MusicLocalSearch.clear(portal.context)
        assertEquals(null, prefs.getString("searches_v1_damaged", null))
        assertTrue("It goes after thirty days", "music_recent_searches" to "searches_v1" in SavedRows.PLACES)
      }
    } finally {
      restart()
    }
  }
}
