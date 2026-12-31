/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.delay

/** What tapping a suggestion does: run a YouTube search (search/artist) or play the song now. */
internal enum class MusicSuggestionKind(val wire: String) { SEARCH("search"), SONG("song"), ARTIST("artist") }

/** One suggestion under the search field; [videoId]/[artist]/[thumb] only for songs. Immutable. */
internal data class MusicSuggestion(
    val text: String,
    val kind: MusicSuggestionKind,
    val videoId: String? = null,
    val artist: String? = null,
    val thumb: String? = null,
    /** A query this Portal searched before (shown with a clock), vs a fresh completion. */
    val recent: Boolean = false,
)

/** A query this Portal searched, newest first. */
internal data class MusicRecentSearch(val query: String, val atMs: Long)

/** Local data the suggestions come from (no YouTube quota). Lists are newest / most relevant first. */
internal data class MusicSuggestSources(
    val searches: List<MusicRecentSearch> = emptyList(),
    val history: List<MusicPlay> = emptyList(),
    val liked: List<YtTrack> = emptyList(),
    val artists: List<String> = emptyList(),
)

/**
 * Search-as-you-type from local data only. Prefix / word-start / contains matching, case and
 * diacritic insensitive; ranked exact prefix > word start > contains, then recent > older (recent
 * searches and plays by time, then liked songs, then followed artists).
 */
internal object MusicSuggest {
  const val MAX_SUGGESTIONS = 8
  const val MIN_CHARS = 1
  const val DEBOUNCE_MS = 150L
  /** With YouTube completions available, at most this many of your own matches come first. */
  const val MAX_LOCAL_WITH_COMPLETIONS = 4

  private enum class Tier { PREFIX, WORD_START, CONTAINS }

  /** [plain] is the suggestion's text as [normalize] leaves it. */
  private data class Candidate(val suggestion: MusicSuggestion, val plain: String, val atMs: Long)

  private val MARKS = Regex("\\p{Mn}+")
  private val SPACES = Regex("\\s+")

  /** Lowercase, accents removed, whitespace collapsed: "Beyoncé  Knowles" → "beyonce knowles". */
  fun normalize(text: String): String =
      Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase(Locale.ROOT).trim().replace(SPACES, " ")

  fun suggest(query: String, sources: MusicSuggestSources): List<MusicSuggestion> =
      kept.suggest(query, sources)

  /**
   * Keeps the accent-free text beside each song from letter to letter while the sources stay equal; anything new, changed
   * or removed in them replaces it all. In memory only. [clean] is [normalize], counted by the tests.
   */
  class Kept(private val clean: (String) -> String = MusicSuggest::normalize) {
    /** Replaced as a whole: two letters may be looked up on two threads at once. */
    @Volatile private var last: Pair<MusicSuggestSources, List<Candidate>>? = null

    fun suggest(query: String, sources: MusicSuggestSources): List<MusicSuggestion> = ranked(query) {
      last?.takeIf { it.first == sources }?.second ?: candidates(sources, clean).also { last = sources to it }
    }
  }

  private val kept = Kept()

  private fun ranked(query: String, candidates: () -> List<Candidate>): List<MusicSuggestion> {
    val q = normalize(query)
    if (q.length < MIN_CHARS) return emptyList()
    return candidates().mapNotNull { c -> tier(c.plain, q)?.let { it to c } }
        .sortedWith(compareBy<Pair<Tier, Candidate>> { it.first }.thenByDescending { it.second.atMs })
        .map { it.second }.distinctBy(::identity).take(MAX_SUGGESTIONS).map { it.suggestion }
  }

  /**
   * Your own matches first (at most [MAX_LOCAL_WITH_COMPLETIONS] when there are completions), then
   * YouTube's search completions as searches, skipping any that repeat a local suggestion's words.
   */
  fun withCompletions(local: List<MusicSuggestion>, completions: List<String>): List<MusicSuggestion> {
    if (completions.isEmpty()) return local.take(MAX_SUGGESTIONS)
    val mine = local.take(MAX_LOCAL_WITH_COMPLETIONS)
    // A song you own and a search with the same words do different things (play vs search): keep both.
    val seen = mine.filter { it.kind != MusicSuggestionKind.SONG }.map { normalize(it.text) }.toMutableSet()
    val web = completions.mapNotNull { text ->
      normalize(text).takeIf { it.isNotEmpty() && seen.add(it) }?.let { MusicSuggestion(text.trim().replace(SPACES, " "), MusicSuggestionKind.SEARCH) }
    }
    return (mine + web).take(MAX_SUGGESTIONS)
  }

  /**
   * The page's rows for [query] (null: none wanted). Your own first matches show at once, YouTube's go below them, so no
   * row moves; without own matches the old rows stay until [all] answers. [current] is what the field asks for now:
   * an answer for older text is thrown away. Runs on the page's thread; [own] and [all] change threads themselves.
   */
  suspend fun follow(
      query: String?,
      current: () -> String?,
      own: suspend (String) -> List<MusicSuggestion>,
      all: suspend (String, List<MusicSuggestion>) -> List<MusicSuggestion>,
      show: (List<MusicSuggestion>) -> Unit,
  ) {
    // Rows of a text that was cleared or searched must not come back under the next one.
    if (query == null) return show(emptyList())
    delay(DEBOUNCE_MS)
    val mine = own(query)
    if (current() != query) return
    if (mine.isNotEmpty()) show(mine.take(MAX_LOCAL_WITH_COMPLETIONS))
    val complete = all(query, mine)
    if (current() == query) show(complete)
  }

  /** Songs are one per video; a search and an artist with the same words are one suggestion. */
  private fun identity(c: Candidate): String =
      if (c.suggestion.kind == MusicSuggestionKind.SONG) "song:${c.suggestion.videoId}" else "words:${c.plain}"

  private fun candidates(sources: MusicSuggestSources, clean: (String) -> String): List<Candidate> {
    fun candidate(suggestion: MusicSuggestion, atMs: Long) = Candidate(suggestion, clean(suggestion.text), atMs)
    fun song(track: YtTrack, atMs: Long) = candidate(
        MusicSuggestion(track.title, MusicSuggestionKind.SONG, track.videoId, track.artist.ifBlank { null },
            track.thumbnailUrl.ifBlank { null }), atMs)
    val plays = MusicHistory.listing(sources.history)
    val searches = sources.searches.map { candidate(MusicSuggestion(it.query, MusicSuggestionKind.SEARCH, recent = true), it.atMs) }
    val played = plays.map { song(it.toTrack(), it.playedAtMs) }
    val playedArtists = plays.filter { it.artist.isNotBlank() }.map { candidate(MusicSuggestion(it.artist, MusicSuggestionKind.ARTIST), it.playedAtMs) }
        .distinctBy { it.plain }
    // Undated sources keep their own order after everything dated (a stable sort).
    val liked = sources.liked.map { song(it, UNDATED) }
    val artists = sources.artists.filter { it.isNotBlank() }
        .map { candidate(MusicSuggestion(it, MusicSuggestionKind.ARTIST), UNDATED) }
    return (searches + played + playedArtists).sortedByDescending { it.atMs } + liked + artists
  }

  /** [t] and [q] are both [normalize]d. */
  private fun tier(t: String, q: String): Tier? {
    if (t.isEmpty()) return null
    return when {
      t.startsWith(q) -> Tier.PREFIX
      wordStarts(t).any { t.startsWith(q, it) } -> Tier.WORD_START
      t.contains(q) -> Tier.CONTAINS
      else -> null
    }
  }

  /** Indices where a word begins (after a space or punctuation). */
  private fun wordStarts(t: String): List<Int> =
      (1 until t.length).filter { !t[it - 1].isLetterOrDigit() && t[it].isLetterOrDigit() }

  private const val UNDATED = Long.MIN_VALUE
}

/** The last [MAX_ENTRIES] searches this Portal ran (stored), newest first, case-insensitively unique. */
internal object MusicRecentSearches {
  const val MAX_ENTRIES = 20
  private const val MAX_QUERY = 100

  fun with(recent: List<MusicRecentSearch>, query: String, atMs: Long): List<MusicRecentSearch> {
    val q = query.trim().replace(Regex("\\s+"), " ").take(MAX_QUERY)
    if (q.length < MusicV3Rules.MIN_QUERY) return recent
    return (listOf(MusicRecentSearch(q, atMs)) + recent.filterNot { it.query.equals(q, ignoreCase = true) })
        .take(MAX_ENTRIES)
  }

  fun encode(recent: List<MusicRecentSearch>): String = org.json.JSONArray().also { array ->
    recent.forEach { array.put(org.json.JSONObject().put("q", it.query).put("at", it.atMs)) }
  }.toString()

  fun decode(text: String?): List<MusicRecentSearch> = read(text).rows.take(MAX_ENTRIES)

  /** A damaged search costs only itself. */
  fun read(text: String?): SavedRows.Read<MusicRecentSearch> = SavedRows.read(text) { row ->
    row.optString("q").takeIf { it.isNotBlank() && it.length <= MAX_QUERY }?.let { MusicRecentSearch(it, row.optLong("at")) }
  }
}
