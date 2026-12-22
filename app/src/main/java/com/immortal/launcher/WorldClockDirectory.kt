/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import java.text.Normalizer
import java.util.Locale

/** What the device's tz and locale data say; behind an interface because `android.icu` doesn't run in JVM tests. */
internal interface WorldClockZoneData {
  /** Every id a time can really be computed for, old spellings included. */
  fun ids(): List<String>
  /** One id for all spellings of a zone; null when the data doesn't know [id]. */
  fun canonical(id: String): String?
  /** The zone's city in the device's language, when the data has one. */
  fun city(id: String): String?
  /** ISO country code. */
  fun region(id: String): String?
  /** The country's names, the one to show first. */
  fun countries(region: String): List<String>
}

/** Whether [a] and [b] are spellings of one zone, by [canonical] ids: Asia/Calcutta and Asia/Kolkata. */
internal fun sameZone(a: String, b: String, canonical: (String) -> String?): Boolean {
  fun one(id: String) = canonical(id) ?: WorldClockCities.olderIds[id]?.let(canonical) ?: id
  return a == b || one(a) == one(b)
}

/** [WorldClockZoneData] on a Portal: [times]' zones with Android's ICU names. Works offline. */
internal class DeviceZoneData(private val locale: Locale, private val times: ZoneTimes) : WorldClockZoneData {
  private val names by lazy { android.icu.text.TimeZoneNames.getInstance(locale) }

  override fun ids(): List<String> = times.ids.sorted()
  // A zone renamed since the device's data was made (Europe/Kyiv) belongs with its older id.
  override fun canonical(id: String): String? =
      deviceCanonical(id) ?: WorldClockCities.olderIds[id]?.let(::deviceCanonical)
  override fun city(id: String): String? = names.getExemplarLocationName(id)
  // Throws for an id newer than ICU's own list.
  override fun region(id: String): String? = runCatching { android.icu.util.TimeZone.getRegion(id) }.getOrNull() ?: times.country(id)
  override fun countries(region: String): List<String> {
    val country = Locale("", region)
    return listOf(country.getDisplayCountry(locale), country.getDisplayCountry(Locale.ENGLISH)).filter { it.isNotBlank() }.distinct()
  }

  companion object {
    private fun deviceCanonical(id: String): String? = android.icu.util.TimeZone.getCanonicalID(id)

    /** [sameZone] on this device; cheap enough for a settings row (no search list needed). */
    fun sameClock(a: String, b: String): Boolean = sameZone(a, b, ::deviceCanonical)
  }
}

/** A search answer: [city] names the clock, [area] (country, or state and country) tells places apart. */
internal data class WorldClockPlace(val city: String, val area: String, val zone: String)

/**
 * Finds a time zone by city or country name, offline: every zone city and country the device knows, plus
 * [WorldClockCities]. Built once per language (about 600 zones), off the main thread.
 */
internal class WorldClockDirectory(private val data: WorldClockZoneData) {
  private class Entry(val place: WorldClockPlace, val zoneCity: Boolean, val weight: Int,
      val city: String, val cityWords: List<String>, val countries: List<String>, val countryWords: List<String>)

  private val known: Set<String>
  /** Any spelling of a zone → the one id clocks are saved with. */
  private val savedId: Map<String, String>
  private val entries: List<Entry>

  init {
    val ids = data.ids()
    known = ids.toSet()
    val saved = HashMap<String, String>()
    val found = ArrayList<Entry>()
    ids.groupBy { data.canonical(it) ?: it }.forEach { (canonical, spellings) ->
      val places = spellings.filter { it.substringBefore('/', "") in AREAS }
      if (places.isEmpty()) return@forEach
      val city = data.city(canonical)?.takeIf { it.isNotBlank() }
      val zone = city?.let { name -> places.firstOrNull { normalize(name).startsWith(normalize(worldClockCity(it))) } }
          ?: canonical.takeIf { it in places } ?: places.first()
      spellings.forEach { saved[it] = zone }
      val region = data.region(canonical)?.takeIf { it.length == 2 && it.all(Char::isLetter) }
      val countries = region?.let(data::countries).orEmpty()
      val terms = countries + listOfNotNull(region?.let(WorldClockCities.countryNicknames::get))
      val more = spellings.flatMap { WorldClockCities.byZone[it].orEmpty() }.distinct()
      val shown = city ?: worldClockCity(zone)
      fun entry(name: String, zoneCity: Boolean, words: List<String>) = Entry(
          WorldClockPlace(name, countries.firstOrNull().orEmpty(), zone), zoneCity, more.size, normalize(name),
          words.flatMap(::words).distinct(), terms.map(::normalize), terms.flatMap(::words).distinct())
      found += entry(shown, true, listOf(shown) + places.map(::worldClockCity))
      more.filter { normalize(it) != normalize(shown) }.forEach { found += entry(it, false, listOf(it)) }
    }
    savedId = saved
    entries = found
  }

  /** [id] as clocks are saved, or null for a zone nothing here has rules for. */
  fun deviceZone(id: String): String? {
    val here = id.takeIf { it in known } ?: WorldClockCities.olderIds[id]?.takeIf { it in known } ?: return null
    return savedId[here] ?: here
  }

  /** Two spellings of one zone, e.g. Asia/Calcutta and Asia/Kolkata. */
  fun sameClock(a: String, b: String): Boolean = sameZone(a, b, data::canonical)

  /** The best [limit] places for "tokyo", "japan", "new y" or "london, united kingdom". */
  fun search(query: String, limit: Int = MAX_RESULTS): List<WorldClockPlace> {
    if (!canSearch(query)) return emptyList()
    val name = normalize(query.substringBefore(','))
    val area = words(query.substringAfter(',', ""))
    if (name.isEmpty()) return emptyList()
    val nameWords = name.split(' ')
    return entries.asSequence()
        .filter { e -> area.all { a -> e.countryWords.any { it.startsWith(a) } } }
        .mapNotNull { e -> rank(e, name, nameWords)?.let { it to e } }
        .sortedWith(compareBy({ it.first }, { !it.second.zoneCity }, { -it.second.weight }, { it.second.city }))
        .map { it.second.place }.take(limit).toList()
  }

  private fun rank(e: Entry, name: String, words: List<String>): Int? {
    fun all(of: List<String>) = words.all { w -> of.any { it.startsWith(w) } }
    return when {
      e.city == name -> 0
      e.city.startsWith(name) -> 1
      all(e.cityWords) -> 2
      e.countries.any { it == name } || name in e.countryWords -> 3
      all(e.countryWords) -> 4
      all(e.cityWords + e.countryWords) -> 5
      else -> null
    }
  }

  companion object {
    const val MAX_RESULTS = 12
    private const val MIN_QUERY = 2
    private val AREAS = setOf("Africa", "America", "Antarctica", "Arctic", "Asia", "Atlantic", "Australia", "Europe",
        "Indian", "Pacific")
    private val MARKS = Regex("\\p{Mn}+")
    private val APOSTROPHES = Regex("['’ʼ.]")
    private val SEPARATORS = Regex("[^\\p{L}\\p{N}]+")

    /** One letter matches half the world; one Chinese or Japanese character can be a whole name's start. */
    fun canSearch(query: String): Boolean =
        normalize(query).let { it.length >= MIN_QUERY || it.any { c -> Character.isIdeographic(c.code) } }

    fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase(Locale.ROOT)
            .replace('ø', 'o').replace('ł', 'l').replace('ı', 'i').replace("ß", "ss")
            .replace(APOSTROPHES, "").replace(SEPARATORS, " ").trim()
            .split(' ').joinToString(" ") { if (it == "saint") "st" else it }

    private fun words(text: String): List<String> = normalize(text).split(' ').filter { it.isNotEmpty() }

    @Volatile private var cached: Pair<Locale, WorldClockDirectory>? = null

    /** Blocking the first time; call it off the main thread. */
    @Synchronized
    fun forDevice(context: Context, locale: Locale): WorldClockDirectory =
        cached?.takeIf { it.first == locale }?.second
            ?: WorldClockDirectory(DeviceZoneData(locale, ZoneTimes.load(context))).also { cached = locale to it }
  }
}
