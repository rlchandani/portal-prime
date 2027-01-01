/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import java.util.Calendar
import java.util.SimpleTimeZone
import java.util.TimeZone
import java.util.Locale
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/**
 * Keyless weather for the header and the photo frame.
 *
 * Robustness matters here: the free IP-geolocation services rate-limit hard
 * (ipapi.co returns HTTP 429 once its quota is hit), which previously blanked the
 * weather everywhere. A place chosen in Settings ([WeatherPlaceConfig]) is used as it is, with no
 * lookup. Otherwise we:
 *   1. resolve the device's location ONCE and cache it (a fixed Portal doesn't
 *      move), so geolocation is hit at most once rather than on every refresh;
 *   2. try multiple geolocators (ipwho.is first — far more generous — then
 *      ipapi.co); and
 *   3. read the temperature from Open-Meteo, which is keyless and reliable.
 */
object Weather {

  private const val PREFS = "immortal_weather"
  private val solarLocationRevision = AtomicLong()
  /** The age clock of every cache here: it runs on in deep sleep, so an answer from before a sleep is old. Tests replace it. */
  @Volatile internal var elapsedMs: () -> Long = { SystemClock.elapsedRealtime() }
  private val solarDays = GoldenHourSolarCache { elapsedMs() }
  // Re-resolve the IP geolocation after this long, so a bad first fix (IP geo can land on the ISP's
  // datacenter city) or a relocated Portal self-corrects instead of being wrong forever.
  private const val HOUR_MS = 60L * 60 * 1000
  private const val DAY_MS = 24 * HOUR_MS
  private const val LOCATION_TTL_MS = 7L * 24 * 60 * 60 * 1000 // 7 days

  /** Moves when the chosen place changes, here or from another Portal: composables that show weather key on it. */
  var placeRevision by mutableIntStateOf(0)
    private set

  private val placeListeners = CopyOnWriteArrayList<() -> Unit>()

  /** [placeRevision] for views: [changed] runs on the writer's thread. Returns the unsubscribe. */
  internal fun observePlace(changed: () -> Unit): () -> Unit {
    placeListeners += changed
    return { placeListeners -= changed }
  }

  /** The one place every reader uses, with its short name ("" while unknown). */
  private data class Location(val lat: Double, val lon: Double, val city: String)

  /** [feelsLike] is Open-Meteo's apparent temperature; null when the response omits it. */
  internal data class Conditions(val temp: Int, val code: Int, val feelsLike: Int? = null)
  // Independent header/card/frame readers share brief current conditions, never failures.
  private val currentConditions = SingleFlightValueCache<String, Conditions>(30_000L, 4, { elapsedMs() })

  private fun conditions(context: Context, at: Location): Conditions {
    val url = currentUrl(at.lat, at.lon, ImmortalSettings.useFahrenheit(context))
    return currentConditions.get(url) { parseCurrent(httpGet(url)) }
  }

  internal fun currentUrl(lat: Double, lon: Double, fahrenheit: Boolean): String {
    val unit = if (fahrenheit) "fahrenheit" else "celsius"
    return "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
        "&current=temperature_2m,apparent_temperature,weather_code&temperature_unit=$unit"
  }

  internal fun parseCurrent(json: String): Conditions {
    val current = JSONObject(json).getJSONObject("current")
    val apparent = current.optDouble("apparent_temperature")
    return Conditions(current.getDouble("temperature_2m").roundToInt(), current.getInt("weather_code"),
        feelsLike = apparent.takeUnless { it.isNaN() }?.roundToInt())
  }

  /**
   * The temperature now with today's [hi] and [lo] at the weather location (null when the answer has none).
   * [endsAt] is that location's midnight, when they stop being today's.
   */
  data class Today(val temp: Int, val code: Int, val hi: Int?, val lo: Int?, val endsAt: Long?)
  private val todayConditions = SingleFlightValueCache<String, Today>(30_000L, 4, { elapsedMs() })

  internal fun todayUrl(lat: Double, lon: Double, fahrenheit: Boolean): String {
    val unit = if (fahrenheit) "fahrenheit" else "celsius"
    return "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
        "&current=temperature_2m,weather_code&daily=temperature_2m_max,temperature_2m_min" +
        "&forecast_days=1&temperature_unit=$unit&timezone=auto"
  }

  internal fun parseToday(json: String): Today {
    val root = JSONObject(json)
    val current = parseCurrent(json)
    val daily = root.optJSONObject("daily")
    fun first(name: String): Int? = daily?.optJSONArray(name)?.optDouble(0)?.takeUnless { it.isNaN() }?.roundToInt()
    return Today(current.temp, current.code, first("temperature_2m_max"), first("temperature_2m_min"), firstDayEnd(root))
  }

  /**
   * The location's midnight at the end of the response's first day, or null when that day can't be read. By the
   * location's zone when the response names one: its UTC offset is that of the moment of the answer, an hour off by the
   * end of a day on which the clock changes.
   */
  private fun firstDayEnd(root: JSONObject): Long? =
      root.optJSONObject("daily")?.optJSONArray("time")?.optString(0)?.let { day ->
        val zone = runCatching { ZoneId.of(root.optString("timezone")) }.getOrNull()
        if (zone != null) return@let runCatching {
          LocalDate.parse(day).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        }.getOrNull()
        val format = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = responseZone(root); isLenient = false }
        runCatching { format.parse(day)!!.time + DAY_MS }.getOrNull()
      }

  /** Null if it can't be fetched (caller can retry). */
  internal fun fetchToday(context: Context): Today? = runCatching {
    val at = location(context) ?: return null
    val url = todayUrl(at.lat, at.lon, ImmortalSettings.useFahrenheit(context))
    todayConditions.get(url) { parseToday(httpGet(url)) }
  }.getOrNull()

  /** Returns e.g. "☀️ 72°", or "" if it can't be fetched (caller can retry). */
  fun fetch(context: Context): String =
      runCatching {
            val current = conditions(context, location(context) ?: return "")
            "${emoji(current.code)} ${current.temp}°"
          }
          .getOrDefault("")

  /** Public accessor for the weather location's lat/lon (looking it up + caching it once if
   * automatic). Used by location-aware features like the ISS pass predictor. Null on
   * failure. */
  fun coordinates(context: Context): Pair<Double, Double>? =
      WeatherPlaceConfig.chosen(context)?.let { it.lat to it.lon } ?: detect(context)

  /** The chosen place, else where the internet connection appears to be. */
  private fun location(context: Context): Location? =
      WeatherPlaceConfig.chosen(context)?.let { Location(it.lat, it.lon, it.city) }
          ?: detect(context)?.let { (lat, lon) -> Location(lat, lon, detectedCity(context)) }

  /** Cached lat/lon, or a fresh geolocation (cached on success). Also caches the city name. */
  private fun detect(context: Context): Pair<Double, Double>? {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    // Use the cached fix only while it's fresh (within the TTL); a stale one falls through to a
    // re-resolve, but the fresh cache still short-circuits the common every-call case.
    val resolvedAt = prefs.getLong("resolved_at", 0L)
    val fresh = System.currentTimeMillis() - resolvedAt < LOCATION_TTL_MS
    if (fresh) {
      prefs.getString("lat", null)?.toDoubleOrNull()?.let { la ->
        prefs.getString("lon", null)?.toDoubleOrNull()?.let { lo -> return la to lo }
      }
    }
    for (url in listOf("https://ipwho.is/", "https://ipapi.co/json/")) {
      val coords =
          runCatching {
                val j = JSONObject(httpGet(url))
                val la = j.optDouble("latitude", Double.NaN)
                val lo = j.optDouble("longitude", Double.NaN)
                val city = j.optString("city", "")
                if (!la.isNaN() && !lo.isNaN() && (la != 0.0 || lo != 0.0)) Triple(la, lo, city)
                else null
              }
              .getOrNull()
      if (coords != null) {
        prefs
            .edit()
            .putString("lat", coords.first.toString())
            .putString("lon", coords.second.toString())
            .putString("city", coords.third)
            .putLong("resolved_at", System.currentTimeMillis())
            .apply()
        return coords.first to coords.second
      }
    }
    // Re-resolve failed (offline?). Fall back to a stale cached fix if we have one — a slightly
    // wrong/old location beats no weather at all until the network returns.
    prefs.getString("lat", null)?.toDoubleOrNull()?.let { la ->
      prefs.getString("lon", null)?.toDoubleOrNull()?.let { lo -> return la to lo }
    }
    return null
  }

  /**
   * The place was chosen, changed or set back to automatic: drop everything worked out for the old one. Automatic also
   * looks the location up again, keeping the last answer only as the offline fallback.
   */
  internal fun onPlaceChanged(context: Context) {
    solarLocationRevision.incrementAndGet()
    solarDays.clear()
    currentConditions.clear()
    todayConditions.clear()
    forecasts.clear()
    if (WeatherPlaceConfig.chosen(context) == null)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("resolved_at").apply()
    ToolsDiscoveryCache.clear()
    HomeWidgetSnapshots.clearWeather()
    placeRevision++
    placeListeners.forEach { it() }
  }

  /** Absolute solar instants, displayed using the weather response's location offset. */
  data class SunTimes(
      val sunriseMillis: Long,
      val sunsetMillis: Long,
      val utcOffsetSeconds: Int = TimeZone.getDefault().getOffset(sunriseMillis) / 1000,
  ) {
    private val locationZone = SimpleTimeZone(utcOffsetSeconds * 1000, "Weather location")

    fun formatted(use24Hour: Boolean): Pair<String, String> {
      val fmt = SimpleDateFormat(if (use24Hour) "HH:mm" else "h:mm a", Locale.getDefault())
          .apply { timeZone = locationZone }
      return fmt.format(java.util.Date(sunriseMillis)) to fmt.format(java.util.Date(sunsetMillis))
    }

    /**
     * How long these are still today's: until the location's midnight. Null when the times name no real day (a place
     * without a sunrise can answer with 1970), which would otherwise be asked for again every minute.
     */
    internal fun leftMs(nowMillis: Long = System.currentTimeMillis()): Long? {
      if (sunriseMillis < 2 * DAY_MS) return null
      val offsetMs = utcOffsetSeconds * 1000L
      return (Math.floorDiv(sunriseMillis + offsetMs, DAY_MS) + 1) * DAY_MS - offsetMs - nowMillis
    }

    /** Sky phase and its solar boundaries must use the same location clock. */
    fun minuteOfDay(millis: Long): Int = Calendar.getInstance(locationZone).run {
      timeInMillis = millis
      get(Calendar.HOUR_OF_DAY) * 60 + get(Calendar.MINUTE)
    }
  }

  /** Today's sunrise + sunset from Open-Meteo (keyless). Null on fetch/parse failure. */
  fun fetchSunTimes(context: Context): SunTimes? = runCatching {
    val (lat, lon) = coordinates(context) ?: return null
    parseSunTimes(httpGet(sunTimesUrl(lat, lon)))
  }.getOrNull()

  /** Two solar days in one request: enough to select the next sunrise and sunset. */
  internal fun fetchSunDays(context: Context): List<SunTimes>? {
    val revision = solarLocationRevision.get()
    val result = solarDays.get(revision) {
      val (lat, lon) = coordinates(context) ?: return@get null
      parseSunDays(httpGet(sunTimesUrl(lat, lon, days = 2)))
    }
    // A re-detect during lookup invalidates this location's result as well as its cached entry.
    return result.takeIf { revision == solarLocationRevision.get() }
  }

  internal fun sunTimesUrl(lat: Double, lon: Double, days: Int = 1): String {
    require(days in 1..2)
    return "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
        "&daily=sunrise,sunset&timezone=auto&forecast_days=$days"
  }

  internal fun parseSunTimes(json: String): SunTimes = parseSunDays(json).first()

  internal fun parseSunDays(json: String): List<SunTimes> {
    val root = JSONObject(json)
    val zone = responseZone(root)
    val daily = root.getJSONObject("daily")
    val sunrises = daily.getJSONArray("sunrise")
    val sunsets = daily.getJSONArray("sunset")
    require(sunrises.length() == sunsets.length()) { "Incomplete solar forecast" }
    val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US)
        .apply { timeZone = zone; isLenient = false }
    return (0 until sunrises.length()).map { index ->
      val sunrise = iso.parse(sunrises.getString(index))!!.time
      val sunset = iso.parse(sunsets.getString(index))!!.time
      SunTimes(sunrise, sunset, zone.getOffset(sunrise) / 1000)
    }
  }

  /** Open-Meteo ISO timestamps use this fixed offset throughout a response, even over DST. */
  private fun responseZone(root: JSONObject): TimeZone {
    if (!root.has("utc_offset_seconds")) return TimeZone.getDefault()
    val offset = root.getInt("utc_offset_seconds")
    require(offset in -18 * 3600..18 * 3600) { "Invalid weather UTC offset" }
    return SimpleTimeZone(offset * 1000, "Weather location")
  }

  /** Last automatically detected city name (empty until geolocation has succeeded once). */
  internal fun detectedCity(context: Context): String =
      context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("city", "") ?: ""

  /** Current conditions for the redesigned weather widget: city, rounded temp, and weather code.
   * [feelsLike] is the rounded apparent temperature, or null when unknown. */
  data class Current(val city: String, val temp: Int, val code: Int, val feelsLike: Int? = null)

  fun fetchCurrent(context: Context): Current? =
      runCatching {
            val at = location(context) ?: return null
            val current = conditions(context, at)
            Current(city = at.city, temp = current.temp, code = current.code,
                feelsLike = current.feelsLike)
          }
          .getOrNull()

  /** One day of the multi-day forecast. [label] is "Today" then "Mon", "Tue", … [rainChance] is
   * the day's highest chance of rain in percent, or null when the response has none. [ahead] counts from the
   * response's first day, 0 for "Today": a day without numbers is left out, so a place in the list says nothing. */
  data class DayForecast(val label: String, val code: Int, val hi: Int, val lo: Int, val rainChance: Int? = null,
      internal val ahead: Int? = null)

  /** One hour of the hourly forecast. [label] is "Now" for the hour it is, then "1 PM", "2 PM", … */
  data class HourForecast(
      val label: String,
      val code: Int,
      val temp: Int,
      internal val instantMillis: Long? = null,
      internal val utcOffsetSeconds: Int = 0,
  )

  /** A combined forecast: both views are fetched in one call so the home-screen
   * widget can switch between hourly and 7-day without re-hitting the network.
   * [endsAt] is the location's midnight, when "Today" stops being today; null when unknown. */
  data class Forecast(val days: List<DayForecast>, val hours: List<HourForecast>, val endsAt: Long? = null) {
    /** The first day of the response; null when it had no numbers for it, never another day instead. */
    internal val today: DayForecast? get() = days.firstOrNull()?.takeIf { (it.ahead ?: 0) == 0 }

    /** How long "Today" is still today, or null when unknown. */
    internal fun leftMs(nowMillis: Long = System.currentTimeMillis()): Long? = endsAt?.let { it - nowMillis }

    /**
     * This forecast without the hours that have passed, so that "Now" is the hour it is at [nowMillis]. When that hour
     * had no numbers, the next one keeps its own time.
     */
    internal fun startingAt(nowMillis: Long): Forecast = copy(hours = hours
        .filter { hour -> hour.instantMillis?.let { it + HOUR_MS > nowMillis } ?: true }
        .mapIndexed { index, hour ->
          if (index == 0 && hour.instantMillis?.let { it <= nowMillis } != false) hour.copy(label = "Now") else hour
        })

    /** Presentation of retained hourly data; does not fetch or replace the forecast. */
    fun hourLabels(use24Hour: Boolean): List<String> {
      val format = SimpleDateFormat(if (use24Hour) "HH" else "h a", Locale.getDefault())
      var offset: Int? = null
      return hours.map { hour ->
        if (hour.label == "Now" || hour.instantMillis == null) hour.label
        else {
          if (offset != hour.utcOffsetSeconds) {
            offset = hour.utcOffsetSeconds
            format.timeZone = SimpleTimeZone(hour.utcOffsetSeconds * 1000, "Weather location")
          }
          format.format(java.util.Date(hour.instantMillis))
        }
      }
    }
  }

  /**
   * Fetches a 7-day daily forecast and the next ~12 hours of hourly forecast from
   * Open-Meteo (keyless), for the home-screen weather widget. Returns null if it
   * can't be fetched (caller can retry). `timezone=auto` makes Open-Meteo return
   * local times, which we parse using the response's fixed UTC offset.
   */
  fun fetchForecast(context: Context): Forecast? = fetchForecast(context) { httpGet(it) }

  /** [fetchForecast] over [get], which returns the body or throws. */
  internal fun fetchForecast(context: Context, get: (String) -> String): Forecast? =
      runCatching {
            val (lat, lon) = coordinates(context) ?: return null
            // °F or °C per the user's setting (default: follow the device locale).
            val url = forecastUrl(lat, lon, ImmortalSettings.useFahrenheit(context))
            sharedForecast(url, ImmortalSettings.use24HourClock(context), get)
          }
          .getOrNull()

  // Home's Weather and Today cards ask at the same moment: they share one download, never a failure.
  private val forecasts = SingleFlightValueCache<Pair<String, Boolean>, Forecast>(30_000L, 4, { elapsedMs() })

  /** The forecast at [url], read with [get] unless another reader has just done so. Throws when it can't be read. */
  internal fun sharedForecast(url: String, use24Hour: Boolean, get: (String) -> String): Forecast =
      forecasts.get(url to use24Hour) { parseForecast(get(url), System.currentTimeMillis(), use24Hour) }

  /** The Open-Meteo request for [fetchForecast]; split out so the unit choice can be
   * verified in tests. `timezone=auto` makes the response use the location's local
   * times, which [parseForecast] reads using the response's fixed UTC offset. */
  internal fun forecastUrl(lat: Double, lon: Double, fahrenheit: Boolean): String {
    val unit = if (fahrenheit) "fahrenheit" else "celsius"
    return "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
        "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
        "&hourly=weather_code,temperature_2m" +
        "&forecast_days=7&temperature_unit=$unit&timezone=auto"
  }

  /** Pure parse of an Open-Meteo forecast response. [nowMillis] is the reference "now"
   * used to drop already-past hours, passed in (rather than read from the clock) so the
   * hourly logic is deterministic under test. */
  internal fun parseForecast(json: String, nowMillis: Long, use24Hour: Boolean = false): Forecast {
    val root = JSONObject(json)
    return Forecast(days = parseDays(root), hours = parseHours(root, nowMillis, use24Hour),
        endsAt = firstDayEnd(root))
  }

  private fun parseDays(root: JSONObject): List<DayForecast> {
    val d = root.getJSONObject("daily")
    val time = d.getJSONArray("time")
    val code = d.getJSONArray("weather_code")
    val hi = d.getJSONArray("temperature_2m_max")
    val lo = d.getJSONArray("temperature_2m_min")
    val rain = d.optJSONArray("precipitation_probability_max")
    val dayFmt = SimpleDateFormat("EEE", Locale.getDefault())
    val isoDate = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    val days = (0 until time.length()).mapNotNull { i ->
      val sky = number(code, i)?.toInt() ?: return@mapNotNull null
      val high = number(hi, i)?.roundToInt() ?: return@mapNotNull null
      val low = number(lo, i)?.roundToInt() ?: return@mapNotNull null
      val label =
          if (i == 0) "Today"
          else runCatching { dayFmt.format(isoDate.parse(time.getString(i))!!) }.getOrDefault("")
      DayForecast(
          label = label,
          code = sky,
          hi = high,
          lo = low,
          rainChance = rain?.takeIf { i < it.length() && !it.isNull(i) }?.optDouble(i)
              ?.takeIf { !it.isNaN() }?.roundToInt()?.coerceIn(0, 100),
          ahead = i)
    }
    // Without a single day it is no forecast: the one shown before stays, and it is asked for again.
    require(days.isNotEmpty() || time.length() == 0) { "A forecast without numbers" }
    return days
  }

  /** The number at [i], or null when the service left it empty. */
  private fun number(values: JSONArray, i: Int): Double? = values.optDouble(i).takeUnless { it.isNaN() }

  private fun parseHours(
      root: JSONObject,
      nowMillis: Long,
      use24Hour: Boolean = false
  ): List<HourForecast> {
    val h = root.getJSONObject("hourly")
    val time = h.getJSONArray("time")
    val code = h.getJSONArray("weather_code")
    val temp = h.getJSONArray("temperature_2m")
    val zone = responseZone(root)
    val isoHour = SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US)
        .apply { timeZone = zone; isLenient = false }
    // 24-hour: a bare hour ("13", "00"); 12-hour: "1 PM".
    val hourFmt = SimpleDateFormat(if (use24Hour) "HH" else "h a", Locale.getDefault())
        .apply { timeZone = zone }
    // Include the current location hour, but never label the previous hour "Now".
    val cutoff = Calendar.getInstance(zone).apply {
      timeInMillis = nowMillis
      set(Calendar.MINUTE, 0)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val out = ArrayList<HourForecast>(12)
    for (i in 0 until time.length()) {
      val t = runCatching { isoHour.parse(time.getString(i))!!.time }.getOrNull() ?: continue
      if (t < cutoff) continue
      val sky = number(code, i)?.toInt() ?: continue
      val degrees = number(temp, i)?.roundToInt() ?: continue
      out.add(
          HourForecast(
              label = if (out.isEmpty() && t <= nowMillis) "Now" else hourFmt.format(java.util.Date(t)),
              code = sky,
              temp = degrees,
              instantMillis = t,
              utcOffsetSeconds = zone.getOffset(t) / 1000))
      if (out.size >= 12) break
    }
    return out
  }

  private fun httpGet(spec: String): String =
      Http.getString(spec, readTimeoutMs = 8000) ?: error("GET failed: $spec")

  fun emoji(code: Int): String =
      when (code) {
        0 -> "☀️"
        1, 2 -> "🌤️"
        3 -> "☁️"
        in 45..48 -> "🌫️"
        in 51..67 -> "🌦️"
        in 71..77 -> "🌨️"
        in 80..82 -> "🌧️"
        in 85..86 -> "🌨️"
        in 95..99 -> "⛈️"
        else -> "🌡️"
      }
}
