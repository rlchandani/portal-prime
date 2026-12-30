/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.net.IDN
import java.net.InetAddress
import java.net.URL

/**
 * What the Web page form makes of an address as people type it: "example.com" gets https://, a page of the home
 * network http://. A public address never gets http://; that must be typed. No look-up and no request. Only for this
 * form: [WebPageUrl] stays strict for the phone, the fleet and what is saved.
 */
internal object WebAddressTyping {
  /** "mailto:", "javascript:", also "http:" without its slashes. "nas:8123" is a name and a port. */
  private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:(?![0-9]+(?:[/?#]|$))")
  private val AUTHORITY_END = charArrayOf('/', '?', '#')
  private val OCTET = Regex("0|[1-9][0-9]{0,2}")
  private val NUMBER = Regex("[0-9]+|0[xX][0-9A-Fa-f]*")

  /** The whole address to use, or null. One that is complete already comes back as [WebPageUrl.normalize] gives it. */
  fun complete(raw: String): String? = WebPageUrl.normalize(raw) ?: added(raw)

  /** The address with what was left out in front, or null when nothing is missing or it can't be used. */
  fun added(raw: String): String? {
    if (WebPageUrl.normalize(raw) != null || raw.any { Character.isISOControl(it) }) return null
    val typed = raw.trim()
    if (SCHEME.containsMatchIn(typed)) return null
    // An email address, or a half-typed "https//".
    val authority = typed.substringBefore(typed.firstOrNull { it in AUTHORITY_END } ?: '/')
    if ('@' in authority || authority.substringBefore(':').lowercase() in setOf("http", "https")) return null
    val secure = WebPageUrl.normalize("https://$typed") ?: return null
    return when (atHome(URL(secure).host)) {
      null -> null
      true -> "http://$typed"
      false -> secure
    }
  }

  /** Whether [host] is in the home network by its looks alone. Null: a number that is no whole IP address. */
  private fun atHome(host: String): Boolean? {
    if (host.startsWith('['))
      return runCatching { isHomeAddress(InetAddress.getByName(host.trim('[', ']').substringBefore('%'))) }.getOrNull()
    // As the browser reads it: "example。com" has a dot too.
    val name = IDN.toASCII(host).trimEnd('.').lowercase()
    val labels = name.split('.')
    if (NUMBER.matches(labels.last())) {
      val bytes = labels.map { label -> label.takeIf(OCTET::matches)?.toInt()?.takeIf { it <= 255 } ?: return null }
      if (bytes.size != 4) return null
      return isHomeAddress(InetAddress.getByAddress(ByteArray(4) { bytes[it].toByte() }))
    }
    // Endings that only home networks use. ".box" is not one of them: it exists on the internet.
    return labels.size == 1 || labels.last() in HOME_ENDINGS || name.endsWith(".home.arpa")
  }

  private fun isHomeAddress(address: InetAddress): Boolean =
      LanUrlPolicy.isPrivateLan(address) || address.isLinkLocalAddress || address.isLoopbackAddress

  private val HOME_ENDINGS = setOf("local", "lan", "internal")
}
