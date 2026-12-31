/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.text.Normalizer
import java.util.Locale

/**
 * How a typed text finds a name: capitals, accents, hyphens and apostrophes don't count. Every typed word must occur, in
 * any order; else the whole text without its spaces ("you tube" for YouTube), but not for one short word, which would be
 * found across the gap of two others ("ea" in Home Assistant). It guesses no typing mistakes. Pure.
 */
internal object SearchWords {
  private val MARKS = Regex("\\p{Mn}+")
  private val LEFT_OUT = Regex("[\\p{Pd}'’‘ʼʻ]")
  private const val ACROSS_GAPS_FROM = 4
  private val SPACES = Regex("[\\s\\p{Z}]+")

  /** A name made ready once, for every key typed after it. */
  class Name(private val text: String) {
    private val folded = fold(text)
    private val joined = folded.replace(" ", "")

    fun matches(typed: Typed): Boolean = when {
      typed.text.isEmpty() -> true
      typed.words.isEmpty() -> text.contains(typed.text) // only a hyphen or an apostrophe
      else -> typed.words.all { it in folded } || (typed.acrossGaps && typed.joined in joined)
    }
  }

  class Typed(typed: String) {
    val text: String = typed.trim()
    val words: List<String> = fold(text).split(' ').filter { it.isNotEmpty() }
    val joined: String = words.joinToString("")
    val acrossGaps: Boolean = words.size > 1 || joined.length >= ACROSS_GAPS_FROM
  }

  /** Nothing typed fits every name. For a list that is searched again and again, [SearchList]. */
  fun matches(text: String, typed: String): Boolean = Name(text).matches(Typed(typed))

  private fun fold(text: String): String =
      Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase(Locale.ROOT)
          .replace('ø', 'o').replace('ł', 'l').replace('ı', 'i').replace("ß", "ss").replace('ς', 'σ')
          .replace(LEFT_OUT, "").replace(SPACES, " ")
}

/** [items] by the name each is searched by. The names are made ready at the first search, once. */
internal class SearchList<T>(private val items: List<T>, private val name: (T) -> String) {
  private val names by lazy { items.map { SearchWords.Name(name(it)) } }

  /** What fits [typed], in the order of [items]; all of them when nothing is typed. */
  fun find(typed: String): List<T> {
    if (typed.isBlank()) return items
    val wanted = SearchWords.Typed(typed)
    return items.filterIndexed { index, _ -> names[index].matches(wanted) }
  }
}

/**
 * What Home's search says when nothing fits [typed]; null while something does, or while it can't be known yet because
 * the apps ([appsKnown]) or the settings ([settings] null) are still being read.
 */
internal fun homeSearchNothing(typed: String, appsKnown: Boolean, apps: List<*>, settings: List<*>?): String? =
    if (typed.isNotBlank() && appsKnown && apps.isEmpty() && settings != null && settings.isEmpty())
      "Nothing found for “${typed.trim()}”."
    else null

/** How many apps Home's search shows itself. */
internal const val HOME_SEARCH_APPS = 6

/** "Browse all apps" is there for more [matches] than are shown, and with [nothing]: Apps also finds folders and packages. */
internal fun homeSearchOffersAllApps(matches: Int, nothing: String?): Boolean = matches > HOME_SEARCH_APPS || nothing != null
