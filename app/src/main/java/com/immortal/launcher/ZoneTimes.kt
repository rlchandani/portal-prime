/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId
import java.time.zone.ZoneRules
import java.util.Date
import java.util.SimpleTimeZone
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The time zone rules built into this device. */
internal interface DeviceZones {
  /** Its IANA release, e.g. "2020d"; null when it can't be told. */
  val version: String?
  val ids: Set<String>
  fun rules(id: String): ZoneRules?
}

internal object AndroidZones : DeviceZones {
  // ICU's copy is the one Android's java.time reads.
  override val version: String? get() = android.icu.util.TimeZone.getTZDataVersion()
  override val ids: Set<String> get() = TimeZone.getAvailableIDs().toSet()
  override fun rules(id: String): ZoneRules? = try {
    ZoneId.of(id).rules
  } catch (_: DateTimeException) {
    null // Not an id this device knows.
  }
}

/**
 * The time in a NAMED zone ("Asia/Amman"), by current rules. Meta stopped updating the Portals' own time zone data
 * (2020d), so countries that changed their clocks since then come out wrong from [TimeZone.getTimeZone] and
 * [ZoneId.of]. This uses the rules shipped in the app while they are newer than the device's, else the device's.
 *
 * Only for places that are named. The Portal's own local time must keep using [TimeZone.getDefault], so the app always
 * agrees with the system clock.
 */
internal class ZoneTimes(
    private val device: DeviceZones,
    shipped: TzdataBundle?,
    private val report: (String, Throwable) -> Unit = { message, e -> Log.w(TAG, message, e) },
    /** Windows zone name → IANA id. */
    private val windows: Map<String, String> = emptyMap(),
) {
  private val shipped: TzdataBundle? = shipped?.takeIf { isNewer(it.version, device.version) }

  /** The release in use. */
  val version: String? get() = shipped?.version ?: device.version
  val ids: Set<String> by lazy { device.ids + this.shipped?.ids.orEmpty() }

  /** Null when neither the app nor the device knows [id]; never a silent GMT. */
  fun rules(id: String): ZoneRules? = shippedRules(id) ?: device.rules(id)

  private fun shippedRules(id: String): ZoneRules? = try {
    shipped?.rules(id)
  } catch (e: Exception) {
    report("shipped rules for $id are unreadable; using the device's", e)
    null
  }

  /**
   * [id]'s current rules where this device gets it wrong (or doesn't know it), else null: for code that must stay
   * exactly as it was in every other zone. Also null for the Portal's own zone [own], under any of its names, so what
   * is local to the Portal keeps agreeing with its clock.
   */
  fun changedRules(id: String, own: String): ZoneRules? {
    val current = shippedRules(id) ?: return null
    val old = device.rules(id) ?: return current.takeIf { id !in device.ids }
    if (old == device.rules(own)) return null
    return current.takeIf { changed.getOrPut(id) { differ(old, current) } }
  }

  private val changed = ConcurrentHashMap<String, Boolean>()

  /** Whether the two ever show another time in the years a calendar or clock can still show. */
  private fun differ(a: ZoneRules, b: ZoneRules): Boolean {
    fun changes(rules: ZoneRules) = generateSequence(rules.nextTransition(COMPARE_FROM)) { rules.nextTransition(it.instant) }
        .map { it.instant }.takeWhile { it < COMPARE_UNTIL }
    return (sequenceOf(COMPARE_FROM) + changes(a) + changes(b)).any { a.getOffset(it) != b.getOffset(it) }
  }

  /** [id]'s offset at [at], as a fixed zone for the java.text formatters; null for an unknown id. */
  fun at(id: String, at: Date): TimeZone? = rules(id)?.let {
    SimpleTimeZone(it.getOffset(Instant.ofEpochMilli(at.time)).totalSeconds * 1000, id)
  }

  /** ISO country code for a zone the device's own names don't have yet. */
  fun country(id: String): String? = shipped?.country(id)

  /** The IANA zone Outlook and Exchange mean by a name such as "Pacific Standard Time"; null for any other name. */
  fun windowsZone(name: String): String? = windows[name]

  companion object {
    private const val TAG = "ZoneTimes"
    private const val ASSET = "tz/tzdata"
    private const val WINDOWS_ASSET = "tz/windows-zones.tsv"
    /** Just before 2020d, the last release the Portals got. */
    private val COMPARE_FROM = Instant.parse("2020-10-01T00:00:00Z")
    private val COMPARE_UNTIL = Instant.parse("2041-01-01T00:00:00Z")

    @Volatile private var loaded: ZoneTimes? = null

    /** The rules once [load] has run in this process, without blocking. */
    fun ready(): ZoneTimes? = loaded

    @Volatile private var app: Context? = null

    /** Lets code without a context use [current]. Reads nothing yet. */
    fun install(context: Context) { app = context.applicationContext }

    /** [load] for code without a context; null before [install] (JVM tests), which means the device's own rules. */
    fun current(): ZoneTimes? = loaded ?: app?.let(::load)

    /** Reads the asset the first time (about 250 KB): call it off the main thread. */
    @Synchronized
    fun load(context: Context): ZoneTimes = loaded
        ?: open(AndroidZones, windows = { context.assets.open(WINDOWS_ASSET).use { it.readBytes() } }) {
          context.assets.open(ASSET).use { it.readBytes() }
        }.also { loaded = it }

    /** The shipped rules from [read] over [device]'s; just [device]'s when they are missing or damaged in any way. */
    fun open(device: DeviceZones, report: (String, Throwable) -> Unit = { message, e -> Log.w(TAG, message, e) },
        windows: () -> ByteArray = { ByteArray(0) }, read: () -> ByteArray): ZoneTimes {
      val shipped = runCatching { TzdataBundle(read()) }
          .onFailure { report("the app's time zone rules can't be read; using the device's", it) }.getOrNull()
      val names = runCatching { windowsNames(windows().toString(Charsets.UTF_8)) }
          .onFailure { report("the Windows time zone names can't be read", it) }.getOrDefault(emptyMap())
      return ZoneTimes(device, shipped, report, names)
    }

    /** "Pacific Standard Time<tab>America/Los_Angeles" lines, made by tools/tz/build-windows-zones.py. */
    fun windowsNames(table: String): Map<String, String> = table.lineSequence()
        .filter { !it.startsWith('#') && '\t' in it }.associate { it.substringBefore('\t') to it.substringAfter('\t') }

    /** An unknown device release counts as old. */
    fun isNewer(shipped: String, device: String?): Boolean {
      val a = requireNotNull(TzdataBundle.RELEASE.matchEntire(shipped)) { "bad release $shipped" }.destructured
      val b = device?.let(TzdataBundle.RELEASE::matchEntire)?.destructured ?: return true
      return compareValuesBy(a, b, { it.component1().toInt() }, { it.component2().length }, { it.component2() }) > 0
    }
  }
}

/**
 * The [ZoneTimes] with every one of [zones] already parsed, or null for the moment that takes the first time in a
 * process. Loading and parsing run off the main thread. When they fail or take longer than [ZONES_PATIENCE_MS], these
 * are the device's own rules until the app's are there: a clock that may be an hour off in a few countries, never an
 * empty card.
 */
@Composable
internal fun rememberZoneTimes(zones: List<String>): ZoneTimes? {
  val context = LocalContext.current.applicationContext
  return rememberZoneTimes(zones, { ZoneTimes.ready() }, { ZoneTimes.load(context) }, { ZoneTimes(AndroidZones, null) })
}

/** [rememberZoneTimes] with its sources: the rules if already loaded, the blocking load, and the device's own rules. */
@Composable
internal fun rememberZoneTimes(zones: List<String>, ready: () -> ZoneTimes?, load: () -> ZoneTimes,
    plain: () -> ZoneTimes, patienceMs: Long = ZONES_PATIENCE_MS): ZoneTimes? {
  var shown by remember {
    mutableStateOf(ready()?.takeIf { warmed.containsAll(zones) }?.let { PreparedZones(it, warmed.toSet()) })
  }
  LaunchedEffect(zones) {
    val late = launch {
      delay(patienceMs)
      if (shown?.covers(zones) != true) shown = prepareZones(zones, Dispatchers.Default, plain)
    }
    try {
      val prepared = prepareZones(zones, Dispatchers.IO, load)
      warmed += zones
      shown = prepared.copy(zones = warmed.toSet())
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w("ZoneTimes", "the time zone rules can't be loaded; using the device's", e)
      shown = prepareZones(zones, Dispatchers.Default, plain)
    } finally {
      late.cancel()
    }
  }
  // Always read the state: a composition that skips it (say, while nothing is loaded) is never told that it changed.
  return shown?.takeIf { it.covers(zones) }?.times
}

private suspend fun prepareZones(zones: List<String>, on: CoroutineDispatcher, source: () -> ZoneTimes): PreparedZones =
    withContext(on) {
      val times = source()
      zones.forEach { times.rules(it) }
      PreparedZones(times, zones.toSet())
    }

/** [times] with [zones] parsed, so reading them costs nothing on the main thread. */
private data class PreparedZones(val times: ZoneTimes, val zones: Set<String>) {
  fun covers(wanted: List<String>): Boolean = zones.containsAll(wanted)
}

/** How long a card may wait for the app's rules before it shows times by the device's own. */
private const val ZONES_PATIENCE_MS = 2_000L

/** Zones parsed so far in this process; main thread only. */
private val warmed = mutableSetOf<String>()
