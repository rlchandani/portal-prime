/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.GZIPOutputStream

internal class RemoteAssetReply(
    val status: Int,
    val contentLength: Long,
    val headers: Map<String, String>,
    private val body: ByteArray,
) {
  fun writeTo(output: OutputStream) { if (status == 200) output.write(body) }
}

/** Provider-owned bytes; compression is bounded by the three bundled remote assets. */
internal class RemoteStaticAsset(
    bytes: ByteArray,
    private val encodeGzip: (ByteArray) -> ByteArray = ::gzipRemoteAssetBytes,
) {
  private class Representation(val bytes: ByteArray, encoding: String) {
    val tag: String = "\"" + encoding + "-" + MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) } + "\""
  }
  private val identity = Representation(bytes.copyOf(), "identity")
  // Each asset has its own lazy lock. A failed compression is remembered too.
  private val gzip: Representation? by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
    runCatching {
      val coded = encodeGzip(identity.bytes.copyOf()).copyOf()
      check(coded.size >= 20 && coded[0] == 0x1f.toByte() &&
          coded[1] == 0x8b.toByte() && coded[2] == 8.toByte())
      Representation(coded, "gzip")
    }.getOrNull()
  }

  fun reply(acceptEncoding: String?, ifNoneMatch: String? = null): RemoteAssetReply {
    val weights = encodingWeights(acceptEncoding)
    val gzipWeight = weights["gzip"] ?: weights["*"] ?: 0
    val identityWeight = weights["identity"] ?: if (weights["*"] == 0) 0 else 1000
    val preferGzip = gzipWeight > 0 &&
        ("identity" !in weights || gzipWeight >= identityWeight)
    val compressed = if (preferGzip) gzip else null
    val selected = when {
      compressed != null && (compressed.bytes.size < identity.bytes.size || identityWeight == 0) -> compressed
      identityWeight > 0 -> identity
      else -> null
    }
    val headers = linkedMapOf("Cache-Control" to "no-cache", "X-Content-Type-Options" to "nosniff",
        "Vary" to "Accept-Encoding")
    if (selected == null) return RemoteAssetReply(406, 0, headers, byteArrayOf())
    headers["ETag"] = selected.tag
    if (selected === compressed) headers["Content-Encoding"] = "gzip"
    val status = if (matchesValidator(ifNoneMatch, selected.tag)) 304 else 200
    // RFC 9110: a 304 has no body; its Content-Length describes the selected 200 representation.
    return RemoteAssetReply(status, selected.bytes.size.toLong(), headers, selected.bytes)
  }
}

private fun encodingWeights(header: String?): Map<String, Int> {
  if (header.isNullOrBlank()) return emptyMap()
  val weights = mutableMapOf<String, Int>()
  for (entry in header.split(',')) {
    val parts = entry.split(';').map { it.trim() }
    val coding = parts.first().lowercase(Locale.ROOT)
    if (coding !in setOf("gzip", "identity", "*")) continue
    val weight = if (parts.size == 1) 1000 else {
      val parameter = parts.getOrNull(1)?.split('=', limit = 2)
      if (parts.size != 2 || parameter?.size != 2 ||
          parameter[0].trim().lowercase(Locale.ROOT) != "q") 0
      else qualityWeight(parameter[1].trim())
    }
    weights[coding] = minOf(weights[coding] ?: 1000, weight)
  }
  return weights
}

private fun qualityWeight(value: String): Int {
  if (!Regex("(?:0(?:\\.\\d{0,3})?|1(?:\\.0{0,3})?)").matches(value)) return 0
  if (value.startsWith('1')) return 1000
  return value.substringAfter('.', "").padEnd(3, '0').toInt()
}

private fun matchesValidator(header: String?, tag: String): Boolean {
  if (header == null) return false
  val value = header.trim()
  if (value == "*") return true
  val tokens = mutableListOf<String>()
  var quoted = false
  var start = 0
  for (index in value.indices) {
    when (value[index]) {
      '"' -> quoted = !quoted
      ',' -> if (!quoted) { tokens.add(value.substring(start, index).trim()); start = index + 1 }
    }
  }
  if (quoted) return false
  tokens.add(value.substring(start).trim())
  val tags = tokens.filter { it.isNotEmpty() }.map { it.removePrefix("W/") }
  if (tags.isEmpty() || tags.any { token ->
      token.length < 2 || token.first() != '"' || token.last() != '"' ||
          token.substring(1, token.lastIndex).any { it == '"' || it.code < 0x21 || it.code == 0x7f }
    }) return false
  return tag in tags
}

internal fun gzipRemoteAssetBytes(bytes: ByteArray): ByteArray {
  val output = ByteArrayOutputStream()
  GZIPOutputStream(output).use { it.write(bytes) }
  return output.toByteArray()
}
