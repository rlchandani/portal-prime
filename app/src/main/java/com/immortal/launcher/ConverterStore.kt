/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.SharedPreferences

/** What the converter converts: a category of [Converter] and two of its units. */
internal data class ConverterChoice(val category: String, val from: String, val to: String) {
  companion object {
    val DEFAULT = ConverterChoice("Length", "m", "ft")

    /** The pair a newly picked [category] starts with; null for an unknown category. */
    fun firstOf(category: String): ConverterChoice? = Converter.unitsOf(category)?.let { units ->
      ConverterChoice(category, units.first(), units.getOrElse(1) { units.first() })
    }
  }
}

/**
 * The last category and units used on this Portal; never the amount. Like [SettingsLastPage] this
 * is where the screen was left, not a user setting, so it has no registry spec. It has a small
 * file of its own because the converter reads it before its first frame.
 */
internal object ConverterStore {
  const val PREFS = "immortal_converter_choice"
  private const val KEY_CHOICE = "choice"
  private const val SEPARATOR = "|"

  fun load(context: Context): ConverterChoice = decode(prefs(context).getString(KEY_CHOICE, null))

  fun save(context: Context, choice: ConverterChoice) {
    val text = listOf(choice.category, choice.from, choice.to).joinToString(SEPARATOR)
    prefs(context).edit().putString(KEY_CHOICE, text).apply()
  }

  /** An unknown category opens the default; an unknown unit opens its category's first pair. */
  fun decode(text: String?): ConverterChoice {
    val parts = text.orEmpty().split(SEPARATOR)
    val first = ConverterChoice.firstOf(parts.first()) ?: return ConverterChoice.DEFAULT
    val units = Converter.unitsOf(first.category).orEmpty()
    return if (parts.size == 3 && parts[1] in units && parts[2] in units)
      ConverterChoice(first.category, parts[1], parts[2])
    else first
  }

  private fun prefs(context: Context): SharedPreferences =
      context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
