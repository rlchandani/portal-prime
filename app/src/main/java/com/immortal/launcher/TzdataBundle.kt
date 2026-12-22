/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.nio.ByteBuffer
import java.time.zone.ZoneRules
import java.util.concurrent.ConcurrentHashMap

/**
 * The time zone rules shipped in the app (`assets/tz/tzdata`, built from an IANA release by tools/tz/build-tzdata.py), in
 * Android's own tzdata file layout. Opening it reads only the index; each zone is parsed when first asked for. Opening a
 * damaged file throws, as does asking for a damaged zone; [ZoneTimes] then uses the device's own rules.
 */
internal class TzdataBundle(private val bytes: ByteArray) {
  /** The IANA release, e.g. "2026f". */
  val version: String
  private class Range(val start: Int, val length: Int)
  private val index: Map<String, Range>
  private val parsed = ConcurrentHashMap<String, ZoneRules>()
  private val countries: Map<String, String>

  init {
    val header = text(0, VERSION_BYTES)
    require(header.startsWith(PREFIX)) { "not tzdata" }
    version = header.removePrefix(PREFIX)
    require(RELEASE.matches(version)) { "bad release name" }
    val buffer = ByteBuffer.wrap(bytes)
    val indexAt = buffer.getInt(VERSION_BYTES)
    val dataAt = buffer.getInt(VERSION_BYTES + Int.SIZE_BYTES)
    val tableAt = buffer.getInt(VERSION_BYTES + 2 * Int.SIZE_BYTES)
    require(indexAt in 0..dataAt && dataAt <= tableAt && tableAt <= bytes.size) { "damaged header" }
    index = (indexAt until dataAt step ENTRY_BYTES).associate { at ->
      text(at, NAME_BYTES) to Range(dataAt + buffer.getInt(at + NAME_BYTES), buffer.getInt(at + NAME_BYTES + Int.SIZE_BYTES))
    }
    require(index.values.all { it.start in dataAt until tableAt && it.length in 1..tableAt - it.start }) { "damaged index" }
    // zone.tab: country code, coordinates, zone id, comments.
    countries = String(bytes, tableAt, bytes.size - tableAt, Charsets.UTF_8).lineSequence()
        .map { it.split('\t') }.filter { it.size >= 3 }.associate { it[2] to it[0] }
  }

  val ids: Set<String> get() = index.keys

  /** ISO country code of a zone's own id (not of old spellings). */
  fun country(id: String): String? = countries[id]

  /** Null for an unknown id. Throws when the zone's data is damaged. */
  fun rules(id: String): ZoneRules? = parsed[id] ?: index[id]?.let { range ->
    TzifRules.parse(bytes.copyOfRange(range.start, range.start + range.length)).also { parsed[id] = it }
  }

  private fun text(at: Int, length: Int): String =
      String(bytes, at, length, Charsets.US_ASCII).substringBefore('\u0000')

  companion object {
    /** IANA release names: the year, then a, b … z, za. */
    val RELEASE = Regex("(\\d{4})([a-z]+)")
    private const val PREFIX = "tzdata"
    private const val VERSION_BYTES = 12
    private const val NAME_BYTES = 40
    private const val ENTRY_BYTES = NAME_BYTES + 3 * Int.SIZE_BYTES
  }
}
