/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.net.URLDecoder
import java.util.Locale

/**
 * What a link on a web page may do. Web addresses and the browser's own kinds go on as they are. Any other link belongs
 * to another app, and none is ever started from a page: the web address the link names itself is opened, or a sentence
 * says why nothing happens. A frame inside the page (often an advertisement) gets neither.
 */
internal class WebAppLinks(private val nowMs: () -> Long) {
  sealed interface Step {
    /** The browser follows it, as before. */
    object Follow : Step
    /** Stay on the page and open [url], a web address, instead. */
    data class Open(val url: String) : Step
    /** Stay on the page and say that the link needs another app. */
    object Tell : Step
    /** Stay on the page. */
    object Ignore : Step
  }

  private val opened = ArrayDeque<Long>()
  private val openedUntapped = ArrayDeque<Long>()
  private var toldMs: Long? = null

  /** [tapped]: somebody touched the page for it, rather than the page going there by itself. */
  fun step(link: String, mainFrame: Boolean, tapped: Boolean): Step {
    if (link.substringBefore(':', "").lowercase(Locale.ROOT) in BROWSER_KINDS) return Step.Follow
    if (!mainFrame) return Step.Ignore
    val now = nowMs()
    opened.forget(now, OPEN_WINDOW_MS)
    openedUntapped.forget(now, UNTAPPED_WINDOW_MS)
    val web = webAddress(link)
    // The page behind the address may send us back here, at once or after a while, and so on for ever.
    if (web != null && opened.size < MAX_OPENED && (tapped || openedUntapped.size < MAX_UNTAPPED)) {
      opened.addLast(now)
      if (!tapped) openedUntapped.addLast(now)
      return Step.Open(web)
    }
    // A page can try many times a second; the sentence is still on the screen then.
    if (toldMs?.let { now - it in 0 until TELL_AGAIN_MS } == true) return Step.Ignore
    toldMs = now
    return Step.Tell
  }

  private fun ArrayDeque<Long>.forget(now: Long, windowMs: Long) {
    while (isNotEmpty() && now - first() !in 0 until windowMs) removeFirst()
  }

  companion object {
    /** Kinds that never leave the browser; what it doesn't allow of them it refuses itself. */
    private val BROWSER_KINDS = setOf("http", "https", "about", "blob", "data", "javascript", "file", "content", "filesystem")
    private const val INTENT = "intent:"
    private const val DETAILS = "#Intent;"
    private const val FALLBACK = "S.browser_fallback_url="
    private const val MAX_OPENED = 2
    private const val OPEN_WINDOW_MS = 10_000L
    private const val MAX_UNTAPPED = 3
    private const val UNTAPPED_WINDOW_MS = 10 * 60_000L
    private const val TELL_AGAIN_MS = 4_000L
    private val WEB = Regex("https?://[^/?#\\\\]+.*", RegexOption.IGNORE_CASE)

    /** The web address an `intent:` link names for a browser without the app, else the one it would hand to the app. */
    internal fun webAddress(link: String): String? {
      if (!link.startsWith(INTENT, ignoreCase = true) || DETAILS !in link) return null
      val details = link.substringAfterLast(DETAILS).split(';')
      val named = details.firstOrNull { it.startsWith(FALLBACK) }?.removePrefix(FALLBACK)?.let(::decoded)
      if (named != null && isWeb(named)) return named
      val scheme = details.firstOrNull { it.startsWith("scheme=") }?.removePrefix("scheme=")?.lowercase(Locale.ROOT)
      if (scheme != "http" && scheme != "https") return null
      return (scheme + ":" + link.substringBeforeLast(DETAILS).drop(INTENT.length)).takeIf(::isWeb)
    }

    private fun isWeb(address: String): Boolean = address.none { it <= ' ' } && WEB.matches(address)

    /** Percent signs only: a plus stays a plus. */
    private fun decoded(text: String): String? = runCatching { URLDecoder.decode(text.replace("+", "%2B"), "UTF-8") }.getOrNull()
  }
}
