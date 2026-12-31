/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import org.json.JSONArray

/**
 * The user's tracked stock tickers for the stocks quote widget. A simple JSON string-array of
 * symbols in SharedPreferences. Credentials live separately in [AlpacaConfig] (shared with the
 * options scanner).
 */
object StocksConfig {

  private const val PREFS = "immortal_stocks"
  private const val KEY = "tickers"

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  // Reuse the pure decode for unchanged stored JSON so a Home resume re-reads the preference without
  // re-parsing it on the main thread (same pattern as HomeWidgetStore/UserLayout).
  private val snapshot = ParsedLayoutSnapshot<List<String>>(emptyList(), TickerSymbol::decodeList)

  fun load(context: Context): List<String> {
    val raw = prefs(context).getString(KEY, null) ?: return emptyList()
    return snapshot.read(raw)
  }

  private fun save(context: Context, tickers: List<String>, removal: Boolean = false) {
    SavedRows.keepDamagedText(prefs(context), KEY, "StocksConfig", TickerSymbol::read, removal)
    val arr = JSONArray()
    tickers.forEach { arr.put(it) }
    prefs(context).edit().putString(KEY, arr.toString()).apply()
  }

  /** Add a ticker (uppercased). Ignores duplicates; false when it can't be a symbol ([TickerSymbol]). */
  fun add(context: Context, ticker: String): Boolean {
    val clean = TickerSymbol.clean(ticker) ?: return false
    val current = load(context)
    if (!current.contains(clean)) save(context, current + clean)
    return true
  }

  fun remove(context: Context, ticker: String) {
    val current = load(context)
    val updated = current.filterNot { it == ticker.trim().uppercase() }
    save(context, updated, removal = updated.size < current.size)
  }
}

/** What may be a US ticker: "BRK.B", "BF-B". Anything else ("T&X") would break the request for the whole list. Pure. */
internal object TickerSymbol {
  const val HELP = "Use letters, digits, a dot or a dash, like BRK.B."
  private val SHAPE = Regex("^[A-Z0-9][A-Z0-9.-]{0,9}$")

  fun clean(raw: String): String? = raw.trim().uppercase(java.util.Locale.ROOT).takeIf(SHAPE::matches)

  /**
   * The symbols in a saved list. One saved before [clean] was checked is left out, so it can't stop the others' prices.
   * One saved twice counts once: symbols are row keys.
   */
  fun decodeList(raw: String): List<String> = read(raw).rows.mapNotNull(::clean).distinct()

  /** What is saved, checked or not: an old symbol that [clean] refuses is no damage. */
  fun read(raw: String?): SavedRows.Read<String> = SavedRows.readValues(raw) { it as? String }
}
