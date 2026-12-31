/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.nio.ByteBuffer
import java.nio.charset.Charset

/** The letters of a news feed: its bytes in the right character set, and HTML's names for letters and signs. Pure. */
internal object NewsLetters {
  private val WINDOWS_1252: Charset = Charset.forName("windows-1252")
  /** Texts called one of these are nearly always windows-1252, which only adds signs such as the curly apostrophe. */
  private val CALLED_LATIN = setOf("iso-8859-1", "iso8859-1", "iso_8859-1", "latin1", "latin-1", "l1", "cp1252", "windows-1252")
  private val CHARSET = Regex("""charset\s*=\s*["']?([^"';\s]+)""", RegexOption.IGNORE_CASE)
  private val XML_ENCODING = Regex("""^\s*<\?xml\b[^>]*?\bencoding\s*=\s*["']([^"']+)["']""")
  /** Sets with one byte a letter, by their Java names: accents in them are hardly ever flawless UTF-8 by chance. */
  private val ONE_BYTE = Regex("^(?:iso-8859-|windows-125)", RegexOption.IGNORE_CASE)
  private const val XML_LINE_BYTES = 256

  /**
   * [bytes] as text: by the byte mark, then the server's [contentType], then the first line of the XML, else UTF-8. An
   * unknown name is passed over. Bytes that are flawless UTF-8 are read so even when they are called ISO-8859 or
   * Windows: many servers say that of every file.
   */
  fun decode(bytes: ByteArray, contentType: String?): String {
    marked(bytes)?.let { (charset, mark) -> return String(bytes, mark, bytes.size - mark, charset) }
    val named = contentType?.let { CHARSET.find(it) }?.groupValues?.get(1)?.let(::charsetOf) ?: xmlCharset(bytes) ?: Charsets.UTF_8
    return String(bytes, if (ONE_BYTE.containsMatchIn(named.name()) && isUtf8(bytes)) Charsets.UTF_8 else named)
  }

  private fun marked(bytes: ByteArray): Pair<Charset, Int>? {
    fun starts(vararg mark: Int) = bytes.size >= mark.size && mark.indices.all { bytes[it] == mark[it].toByte() }
    return when {
      starts(0xEF, 0xBB, 0xBF) -> Charsets.UTF_8 to 3
      starts(0xFE, 0xFF) -> Charsets.UTF_16BE to 2
      starts(0xFF, 0xFE) -> Charsets.UTF_16LE to 2
      else -> null
    }
  }

  /** A first line that can be read byte by byte is not UTF-16 or UTF-32, whatever it says. */
  private fun xmlCharset(bytes: ByteArray): Charset? =
      XML_ENCODING.find(String(bytes, 0, minOf(bytes.size, XML_LINE_BYTES), Charsets.ISO_8859_1))?.groupValues?.get(1)
          ?.let(::charsetOf)?.takeUnless { it.name().startsWith("UTF-16") || it.name().startsWith("UTF-32") }

  private fun charsetOf(name: String): Charset? =
      if (name.trim().lowercase(java.util.Locale.ROOT) in CALLED_LATIN) WINDOWS_1252
      else runCatching { Charset.forName(name.trim()) }.getOrNull()

  // A new decoder reports every fault instead of writing "\uFFFD".
  private fun isUtf8(bytes: ByteArray): Boolean =
      runCatching { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)) }.isSuccess

  /** HTML's names beyond XML's five. In capitals they are other letters. */
  private val NAMES: Map<String, String> = ("ndash \u2013 mdash \u2014 lsquo \u2018 rsquo \u2019 sbquo \u201A ldquo \u201C " +
      "rdquo \u201D bdquo \u201E lsaquo \u2039 rsaquo \u203A laquo \u00AB raquo \u00BB hellip \u2026 bull \u2022 middot \u00B7 " +
      "euro \u20AC pound \u00A3 yen \u00A5 cent \u00A2 deg \u00B0 copy \u00A9 reg \u00AE trade \u2122 times \u00D7 " +
      "frac12 \u00BD frac14 \u00BC frac34 \u00BE iexcl \u00A1 iquest \u00BF szlig \u00DF " +
      "agrave \u00E0 aacute \u00E1 acirc \u00E2 atilde \u00E3 auml \u00E4 aring \u00E5 aelig \u00E6 ccedil \u00E7 " +
      "egrave \u00E8 eacute \u00E9 ecirc \u00EA euml \u00EB igrave \u00EC iacute \u00ED icirc \u00EE iuml \u00EF ntilde \u00F1 " +
      "ograve \u00F2 oacute \u00F3 ocirc \u00F4 otilde \u00F5 ouml \u00F6 oslash \u00F8 ugrave \u00F9 uacute \u00FA ucirc \u00FB " +
      "uuml \u00FC yacute \u00FD oelig \u0153 scaron \u0161 " +
      "Agrave \u00C0 Aacute \u00C1 Acirc \u00C2 Atilde \u00C3 Auml \u00C4 Aring \u00C5 AElig \u00C6 Ccedil \u00C7 " +
      "Egrave \u00C8 Eacute \u00C9 Ecirc \u00CA Euml \u00CB Igrave \u00CC Iacute \u00CD Icirc \u00CE Iuml \u00CF Ntilde \u00D1 " +
      "Ograve \u00D2 Oacute \u00D3 Ocirc \u00D4 Otilde \u00D5 Ouml \u00D6 Oslash \u00D8 Ugrave \u00D9 Uacute \u00DA Ucirc \u00DB " +
      "Uuml \u00DC Yacute \u00DD OElig \u0152 Scaron \u0160")
      .split(' ').chunked(2).associate { (name, sign) -> name to sign } + mapOf("nbsp" to " ", "shy" to "")
  private val NAME = Regex("&([A-Za-z][A-Za-z0-9]{1,7});")

  /** Each known name in [text] once, in one pass; an unknown one stays as it is. */
  fun named(text: String): String =
      if ('&' !in text) text else NAME.replace(text) { NAMES[it.groupValues[1]] ?: it.value }
}
