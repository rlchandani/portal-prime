/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.net.URI
import java.util.Locale

internal fun approvedEditorsCredential(draft: String, stored: String): String =
    draft.trim().ifBlank { stored }

/**
 * The token to try at [url]: a typed one, else the saved one, but only at the address it was saved for. A mistyped or
 * changed address would otherwise hand the token to another device. "" when it has to be typed again.
 */
internal fun approvedEditorsTokenFor(url: String, draft: String, savedUrl: String, saved: String): String =
    draft.trim().ifBlank { if (sameServer(url, savedUrl)) saved else "" }

/** Same host and port, and never a step down from https to http. */
private fun sameServer(a: String, b: String): Boolean = runCatching {
    fun parts(value: String) = URI(value.trim()).let { u ->
        val scheme = u.scheme.lowercase(Locale.ROOT)
        Triple(scheme, u.host.lowercase(Locale.ROOT), if (u.port >= 0) u.port else if (scheme == "https") 443 else 80)
    }
    parts(a) == parts(b)
}.getOrDefault(false)

/** An Alpaca key and secret belong together: both typed, or both left blank to keep the saved pair. Null = one missing. */
internal fun approvedEditorsKeyPair(key: String, secret: String, savedKey: String, savedSecret: String): Pair<String, String>? {
    val pair = when {
        key.isBlank() && secret.isBlank() -> savedKey to savedSecret
        key.isBlank() || secret.isBlank() -> return null
        else -> key.trim() to secret.trim()
    }
    return pair.takeIf { it.first.isNotBlank() && it.second.isNotBlank() }
}

internal fun approvedEditorsHttpUrl(value: String): Boolean = runCatching {
    val uri = URI(value.trim())
    uri.scheme?.lowercase(Locale.ROOT) in setOf("http", "https") && !uri.host.isNullOrBlank()
}.getOrDefault(false)

/** Well-known tickers that aren't in [COIN_SUGGESTIONS], with their CoinGecko ids. */
private val COIN_TICKERS = mapOf("BNB" to "binancecoin", "TRX" to "tron", "XLM" to "stellar", "SHIB" to "shiba-inu",
    "USDT" to "tether", "USDC" to "usd-coin", "BCH" to "bitcoin-cash", "UNI" to "uniswap", "ATOM" to "cosmos",
    "XMR" to "monero", "ETC" to "ethereum-classic", "HBAR" to "hedera-hashgraph")

/** The CoinGecko id for what was typed: people type the ticker ("btc"), which CoinGecko doesn't answer to. */
internal fun approvedEditorsCryptoId(typed: String): String {
    val ticker = typed.trim().uppercase(Locale.ROOT)
    return COIN_SUGGESTIONS.firstOrNull { it.second == ticker }?.first ?: COIN_TICKERS[ticker] ?: typed.trim()
}

internal fun approvedEditorsCryptoSymbol(id: String, symbol: String): String =
    symbol.trim().ifBlank { id.trim() }.uppercase(Locale.ROOT)

/** All request transitions occur on the UI thread, including the final commit check. */
internal class ApprovedEditorsRequestGate {
    private var revision = 0L
    fun begin(): Long = ++revision
    fun cancel() { revision++ }
    fun isCurrent(request: Long): Boolean = request == revision
}

internal data class ApprovedEditorsEntity(val id: String, val name: String) {
    val domain = id.substringBefore('.', "")
    val searchText = "$name\n$id".lowercase(Locale.ROOT)
}

internal data class ApprovedEditorsHaGroup(
    val domain: String, val total: Int, val expanded: Boolean,
    val shown: List<ApprovedEditorsEntity>, val hidden: Int,
)

private val APPROVED_EDITORS_HA_ORDER = listOf(
    "light", "switch", "fan", "scene", "script", "automation", "input_boolean",
    "climate", "cover", "media_player", "binary_sensor", "sensor", "person",
    "device_tracker", "weather", "sun")

/** Entities a group shows while browsing, and the most it shows for a search (narrow it for more). */
internal const val APPROVED_EDITORS_HA_BROWSE_SHOWN = 12
internal const val APPROVED_EDITORS_HA_SEARCH_SHOWN = 50

internal fun approvedEditorsHaGroups(
    entities: List<ApprovedEditorsEntity>, query: String, expandedDomains: Set<String>,
): List<ApprovedEditorsHaGroup> {
    val q = query.trim().lowercase(Locale.ROOT)
    val matching = if (q.isEmpty()) entities else entities.filter { q in it.searchText }
    return matching.groupBy { it.domain }.entries.sortedWith(
        compareBy({ APPROVED_EDITORS_HA_ORDER.indexOf(it.key).let { i ->
            if (i < 0) APPROVED_EDITORS_HA_ORDER.size else i
        } }, { it.key })
    ).map { (domain, group) ->
        val expanded = q.isNotEmpty() || domain in expandedDomains
        val shown = if (!expanded) emptyList() else group.take(
            if (q.isNotEmpty()) APPROVED_EDITORS_HA_SEARCH_SHOWN else APPROVED_EDITORS_HA_BROWSE_SHOWN)
        ApprovedEditorsHaGroup(domain, group.size, expanded, shown,
            if (expanded) group.size - shown.size else 0)
    }
}
