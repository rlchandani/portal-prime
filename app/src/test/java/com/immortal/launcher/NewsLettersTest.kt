/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Test

/** Accents, apostrophes and dashes in headlines, whatever the feed's character set and way of writing them. */
class NewsLettersTest {
  private val latin = Charset.forName("windows-1252")
  /** An accent, a curly apostrophe (only in windows-1252) and a dash. */
  private val title = "Caf\u00E9: it\u2019s open \u2013 now"

  private fun feed(encoding: String? = null, text: String = title) =
      (encoding?.let { "<?xml version=\"1.0\" encoding=\"$it\"?>\n" } ?: "") + "<rss><item><title>$text</title></item></rss>"

  private fun titleOf(bytes: ByteArray, contentType: String? = null) =
      NewsFeed.parse(NewsLetters.decode(bytes, contentType)).single().title

  @Test fun theServersAnswerNamesTheCharacterSet() {
    for (name in listOf("windows-1252", "ISO-8859-1", "\"iso-8859-1\"", "latin1"))
      assertEquals(name, title, titleOf(feed().toByteArray(latin), "text/xml; charset=$name"))
    assertEquals(title, titleOf(feed().toByteArray(), "application/rss+xml; Charset=UTF-8"))
    val greek = "\u0391\u03B8\u03AE\u03BD\u03B1"
    assertEquals(greek, titleOf(feed(text = greek).toByteArray(Charset.forName("ISO-8859-7")), "text/xml;charset=iso-8859-7"))
  }

  @Test fun elseTheFirstLineOfTheXmlDoes() {
    for (type in listOf(null, "text/xml", "text/xml; charset=no-such-set", "text/xml; charset=")) {
      assertEquals("$type", title, titleOf(feed("ISO-8859-1").toByteArray(latin), type))
      assertEquals("$type", title, titleOf(feed("UTF-8").toByteArray(), type))
    }
  }

  @Test fun elseItIsUtf8() {
    assertEquals(title, titleOf(feed().toByteArray()))
    assertEquals("an unknown name", title, titleOf(feed("no such set").toByteArray()))
    assertEquals("readable byte by byte, so not UTF-16", title, titleOf(feed("UTF-16").toByteArray()))
  }

  @Test fun aByteMarkWinsAndIsNotPartOfTheText() {
    val wrong = "text/xml; charset=ISO-8859-1"
    for ((mark, charset) in listOf(byteArrayOf(-17, -69, -65) to Charsets.UTF_8, byteArrayOf(-2, -1) to Charsets.UTF_16BE,
        byteArrayOf(-1, -2) to Charsets.UTF_16LE))
      assertEquals(charset.name(), feed(), NewsLetters.decode(mark + feed().toByteArray(charset), wrong))
  }

  /** Many servers call every file Latin; such feeds were right before and stay so. */
  @Test fun flawlessUtf8CalledLatinIsStillUtf8() {
    for (name in listOf("ISO-8859-15", "iso-8859-2", "latin9", "windows-1250", "cp1251")) {
      assertEquals(name, title, titleOf(feed().toByteArray(), "text/xml; charset=$name"))
      assertEquals(name, title, titleOf(feed(name).toByteArray()))
    }
    assertEquals("really ISO-8859-15", "5 \u20AC", titleOf(feed("ISO-8859-15", "5 \u20AC").toByteArray(Charset.forName("ISO-8859-15"))))
    assertEquals(title, titleOf(feed("UTF-8").toByteArray(), "text/xml; charset=ISO-8859-1"))
    assertEquals(title, titleOf(feed("ISO-8859-1").toByteArray()))
  }

  @Test fun nothingAtAllIsNoFault() = assertEquals("", NewsLetters.decode(ByteArray(0), null))

  @Test fun commonNamesBecomeTheirSigns() = mapOf(
      "it&rsquo;s" to "it\u2019s", "Caf&eacute;" to "Caf\u00E9", "&Eacute;cole" to "\u00C9cole", "a&mdash;b" to "a\u2014b",
      "1&ndash;2" to "1\u20132", "a&nbsp;b" to "a b", "&ldquo;Hi&rdquo;" to "\u201CHi\u201D", "so&hellip;" to "so\u2026",
      "&euro;5" to "\u20AC5", "&uuml;ber" to "\u00FCber", "&frac12;" to "\u00BD", "co&shy;op" to "coop",
  ).forEach { (raw, shown) -> assertEquals(raw, shown, NewsFeed.clean(raw)) }

  @Test fun anUnknownNameStays() {
    for (raw in listOf("AT&T; now", "a &nosuch; b", "R&D", "Q&A;", "&rsquo", "&averyveryLongName;")) assertEquals(raw, NewsFeed.clean(raw))
  }

  @Test fun aFeedThatPacksHtmlTwiceIsReadToo() {
    assertEquals("it\u2019s", NewsFeed.clean("it&amp;rsquo;s"))
    assertEquals("Each only once", "it&rsquo;s".replace("&", "&amp;"), NewsFeed.clean("it&amp;amp;rsquo;s"))
    assertEquals("it\u2019s", NewsFeed.clean("<![CDATA[it&rsquo;s]]>"))
  }
}
