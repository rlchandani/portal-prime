/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.os.SystemClock
import android.util.Log

/**
 * Keyless news headlines from public RSS 2.0 / Atom feeds — the "paste a public URL" model, like
 * [CalendarFeed]'s ICS links. No API key, no NewsAPI (which bans production use).
 *
 * Deliberately hand-rolled string parsing rather than `XmlPullParser`, matching [CalendarFeed]'s
 * approach: [parse] is pure and unit-testable on the plain JVM (no Android XML runtime / Robolectric).
 * It's tolerant by design — it locates `<item>` (RSS) or `<entry>` (Atom) blocks, pulls the title +
 * link, strips CDATA, decodes the common HTML entities, and skips anything it can't make sense of
 * rather than throwing. A feed that half-parses still shows the headlines it could read.
 *
 * Results are cached via [HttpCache] so the widget renders instantly and survives brief offline
 * periods by serving the last-fetched headlines.
 */
object NewsFeed {

  private const val CACHE_KEY = "news_feed"
  // Headlines don't change minute-to-minute on a wall display; a 15-min freshness window keeps
  // network use light while staying current enough.
  private const val TTL_MS = 15L * 60 * 1000

  private const val TAG = "NewsFeed"
  /** Root elements of RSS 2.0, Atom and RSS 1.0, without a namespace prefix. */
  private val FEED_ROOTS = listOf("rss", "feed", "RDF")

  private val reader = NewsFeedReader(
      download = { url ->
        Http.getDecoded(url, headers = mapOf("Accept" to "application/rss+xml, application/atom+xml, application/xml, text/xml, */*"),
            decode = NewsLetters::decode)
      },
      elapsedMs = { SystemClock.elapsedRealtime() },
      onRefused = { Log.w(TAG, "a feed address answered with something that is not a feed") },
      ttlMs = TTL_MS)

  /** Greatest number of headlines we keep per feed, to bound the widget. */
  const val MAX_HEADLINES = 8

  /**
   * One parsed headline: the title, the (optional) article link, and when it was published (null when the feed gives
   * no readable date). [source] is set only for the News card's line under it ([NewsSource.named]).
   */
  data class Headline(val title: String, val link: String?, val publishedMs: Long? = null, val source: String? = null)

  /**
   * What one feed gave: its headlines and when they were downloaded (0 = unknown). [fresh] is false for a saved copy
   * after a failed download; one that is still young enough to need no download counts as fresh.
   */
  internal data class Copy(val headlines: List<Headline>, val savedAtMs: Long, val fresh: Boolean)

  /**
   * Fetch and parse headlines for a single feed [url]. Blocking — call from a background dispatcher.
   * Returns an empty list only when there's no cached data AND the network/parse fails.
   */
  fun fetch(context: Context, url: String): List<Headline> = read(context, url)?.headlines.orEmpty()

  /** [fetch], but null when the feed could not be read and nothing is saved. Blocking. */
  internal fun read(context: Context, url: String): Copy? = reader.read(context, url)

  /** The last saved headlines of [url], however old, without the network; null when there are none. Reads the disk. */
  internal fun saved(context: Context, url: String): Copy? =
      HttpCache.saved(context, cacheKey(url.trim()))?.let(::copyOf)?.takeIf { it.headlines.isNotEmpty() }

  internal fun copyOf(answer: HttpCache.Dated) = Copy(parse(answer.value), answer.savedAtMs, answer.fresh)

  internal fun cacheKey(cleanUrl: String) = "$CACHE_KEY:$cleanUrl"

  /**
   * False for a web page sent in place of the feed (a sign-in or error page with status 200): it must not replace
   * the saved headlines. A feed is a document whose root is RSS, Atom or RDF (even without items), or anything
   * [parse] finds a headline in.
   */
  internal fun looksLikeFeed(body: String): Boolean {
    val root = rootElement(body)?.substringAfterLast(':')
    return FEED_ROOTS.any { it.equals(root, ignoreCase = true) } || parse(body).isNotEmpty()
  }

  /** The name of the first element after any BOM, declaration, comments and DOCTYPE; null when there is none. */
  private fun rootElement(body: String): String? {
    var at = 0
    while (true) {
      while (at < body.length && (body[at].isWhitespace() || body[at] == '\uFEFF')) at++
      at = when {
        body.startsWith("<?", at) -> endOf(body, "?>", at + 2)
        body.startsWith("<!--", at) -> endOf(body, "-->", at + 4)
        body.startsWith("<!DOCTYPE", at, ignoreCase = true) -> endOfDoctype(body, at)
        body.startsWith("<", at) -> {
          val end = (at + 1 until body.length).firstOrNull { body[it].isWhitespace() || body[it] == '>' || body[it] == '/' }
          return body.substring(at + 1, end ?: body.length)
        }
        else -> return null
      } ?: return null
    }
  }

  /** The index just after the next [mark] from [from], or null. */
  private fun endOf(body: String, mark: String, from: Int): Int? =
      body.indexOf(mark, from).takeIf { it >= 0 }?.let { it + mark.length }

  /** A DOCTYPE may hold its own declarations in [ ]; their '>' does not end it. */
  private fun endOfDoctype(body: String, from: Int): Int? {
    val end = endOf(body, ">", from) ?: return null
    val subset = body.indexOf('[', from)
    if (subset < 0 || subset >= end) return end
    return endOf(body, "]", subset)?.let { endOf(body, ">", it) }
  }

  // --- parsing (pure; unit-tested) --------------------------------------------

  /**
   * Parse an RSS 2.0 or Atom document into ordered headlines. Handles both `<item>` (RSS) and
   * `<entry>` (Atom) blocks; for each it extracts the `<title>` and a link (`<link>href</link>`
   * for RSS, or an Atom `<link href="…">`), and the publication time (RSS `<pubDate>`, Atom
   * `<published>`/`<updated>`). CDATA and HTML entities are decoded. Malformed input yields an empty
   * list rather than throwing.
   */
  internal fun parse(xml: String): List<Headline> =
      runCatching {
            val blocks = extractBlocks(xml, "item").ifEmpty { extractBlocks(xml, "entry") }
            // A sequence, so only the headlines that are kept have their link and date read.
            blocks.asSequence()
                .mapNotNull { block ->
                  val title = firstTag(block, "title")?.let { clean(it) }
                  if (title.isNullOrBlank()) return@mapNotNull null
                  Headline(title = title, link = extractLink(block), publishedMs = publishedMs(block))
                }
                .take(MAX_HEADLINES)
                .toList()
          }
          .getOrDefault(emptyList())

  /**
   * [parse] with each headline's publication time beside it (null when it has none), for the News widget's topic
   * feeds ("AI and chips · 2 h"). Pure.
   */
  internal fun parseDated(xml: String?): List<Pair<Headline, Long?>> =
      parse(xml.orEmpty()).map { it to it.publishedMs }

  /** The feed an Atom entry was copied from; its own dates are not the article's. */
  private val SOURCE_ELEMENT =
      Regex("<source(?:\\s[^>]*)?(?<!/)>.*?</source>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

  private fun publishedMs(block: String): Long? {
    val own = block.replace(SOURCE_ELEMENT, "")
    val raw = (firstTag(own, "pubDate") ?: firstTag(own, "published") ?: firstTag(own, "updated"))
        ?.let { clean(it) } ?: return null
    // Milliseconds inside the catch too: a year that parses can still be too large for them.
    return runCatching { java.time.ZonedDateTime.parse(raw, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME) }
        .recoverCatching { java.time.OffsetDateTime.parse(raw).toZonedDateTime() }
        .mapCatching { it.toInstant().toEpochMilli() }
        .getOrNull()
  }

  /** All inner-text spans for `<tag …>…</tag>` occurrences (handles attributes on the open tag). */
  /**
   * When the newest item in [xml] was published: RSS `<pubDate>` (RFC 1123) or Atom `<published>`/`<updated>`
   * (ISO 8601). Null when there are no readable dates. Pure; for "fresh headlines" on Home's interest chips.
   */
  internal fun newestPublishedMs(xml: String?): Long? = runCatching {
    val blocks = extractBlocks(xml ?: return null, "item").ifEmpty { extractBlocks(xml, "entry") }
    blocks.mapNotNull(::publishedMs).maxOrNull()
  }.getOrNull()

  private fun extractBlocks(xml: String, tag: String): List<String> {
    val out = ArrayList<String>()
    val open = "<$tag"
    var searchFrom = 0
    while (true) {
      val openIdx = xml.indexOf(open, searchFrom, ignoreCase = true)
      if (openIdx < 0) break
      // Ensure this is the element, not a longer name (e.g. <item> vs <itemssomething>).
      val after = xml.getOrNull(openIdx + open.length)
      if (after != null && after != '>' && after != ' ' && after != '\t' && after != '\n' && after != '\r' && after != '/') {
        searchFrom = openIdx + open.length
        continue
      }
      val openEnd = xml.indexOf('>', openIdx)
      if (openEnd < 0) break
      val closeIdx = xml.indexOf("</$tag>", openEnd, ignoreCase = true)
      if (closeIdx < 0) break
      out.add(xml.substring(openEnd + 1, closeIdx))
      searchFrom = closeIdx + tag.length + 3
    }
    return out
  }

  /** Inner text of the first `<tag …>…</tag>` in [block], or null. */
  private fun firstTag(block: String, tag: String): String? {
    val open = "<$tag"
    val openIdx = block.indexOf(open, ignoreCase = true)
    if (openIdx < 0) return null
    val openEnd = block.indexOf('>', openIdx)
    if (openEnd < 0) return null
    val closeIdx = block.indexOf("</$tag>", openEnd, ignoreCase = true)
    if (closeIdx < 0) return null
    return block.substring(openEnd + 1, closeIdx)
  }

  /**
   * Pull the article link from an entry block: RSS `<link>URL</link>` (inner text), or an Atom
   * `<link href="URL" …/>` attribute. Prefer non-empty RSS text, then the first Atom alternate
   * link. An omitted Atom relation defaults to alternate; self and enclosure links are not articles.
   */
  private fun extractLink(block: String): String? {
    firstTag(block, "link")?.let { inner ->
      val text = clean(inner)
      if (text.startsWith("http")) return text
    }
    val linkTags = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(block)
    // Read complete quoted attributes so data-href or text inside another value cannot become href.
    val attributes = Regex("""\s+([A-Za-z_:][A-Za-z0-9_.:-]*)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
    for (linkTag in linkTags) {
      var href: String? = null
      var relation: String? = null
      for (attribute in attributes.findAll(linkTag.value)) {
        val name = attribute.groupValues[1]
        val value = attribute.groups[2]?.value ?: attribute.groupValues[3]
        when {
          name.equals("href", ignoreCase = true) -> href = value
          name.equals("rel", ignoreCase = true) -> relation = value
        }
      }
      if (relation != null && relation != "alternate") continue
      val link = href?.let { clean(it) }?.takeIf { it.isNotBlank() } ?: continue
      return link
    }
    return null
  }

  /** Strip CDATA wrappers, decode the common entities, collapse whitespace, trim. */
  internal fun clean(raw: String): String {
    var s = raw.trim()
    // Unwrap one or more CDATA sections.
    s = s.replace(Regex("<!\\[CDATA\\[(.*?)]]>", setOf(RegexOption.DOT_MATCHES_ALL))) { it.groupValues[1] }
    // Decode numeric references before &amp; so escaped references remain literal.
    s = s.replace(Regex("&#(?:([0-9]+)|[xX]([0-9a-fA-F]+));")) { reference ->
      val codePoint = reference.groups[1]?.value?.toIntOrNull()
          ?: reference.groups[2]?.value?.toIntOrNull(16)
      if (codePoint != null && codePoint in 1..0x10FFFF && codePoint !in 0xD800..0xDFFF)
        String(Character.toChars(codePoint))
      else reference.value
    }
    s =
        s.replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&#x27;", "'")
    // After &amp;, as many feeds pack HTML twice ("&amp;rsquo;").
    return NewsLetters.named(s).replace(Regex("\\s+"), " ").trim()
  }
}

/**
 * Reads one feed through [HttpCache]. An answer that is not a feed never replaces the saved copy, and its address
 * is left alone for [ttlMs], as a good answer would be: Home retries every minute while it has no headlines.
 * Refusals are kept in memory only, by address, on the [elapsedMs] clock; a failed download is not one.
 */
internal class NewsFeedReader(
    private val download: (String) -> String?,
    private val elapsedMs: () -> Long,
    private val onRefused: () -> Unit,
    private val ttlMs: Long,
) {
  /** Address to the time of its last refusal, oldest first. Replaced, never edited; guarded by this. */
  private var refused: Map<String, Long> = emptyMap()

  /** The headlines, or null when the feed could not be read and nothing is saved. Blocking. */
  fun read(context: Context, url: String): NewsFeed.Copy? {
    val clean = url.trim()
    if (clean.isBlank()) return null
    return HttpCache.getOrFetchDated(context, NewsFeed.cacheKey(clean), ttlMs, aheadIsFresh = false) {
      if (isRefused(clean)) null else download(clean)?.takeIf { accept(clean, it) }
    }?.let(NewsFeed::copyOf)
  }

  private fun accept(url: String, body: String): Boolean {
    if (NewsFeed.looksLikeFeed(body)) return true
    remember(url)
    onRefused()
    return false
  }

  @Synchronized
  private fun isRefused(url: String): Boolean = refused[url]?.let { elapsedMs() - it < ttlMs } ?: false

  @Synchronized
  private fun remember(url: String) {
    refused = ((refused - url).toList() + (url to elapsedMs())).takeLast(MAX_REFUSED).toMap()
  }

  companion object {
    /** More addresses than a household adds. */
    const val MAX_REFUSED = 32
  }
}
