/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.text.format.DateFormat
import java.util.Locale

/**
 * Immortal's own user preferences (as opposed to the screensaver's, which live in
 * [ScreensaverConfig]). Reached from the "Immortal" tile in the launcher's
 * Settings folder. Everything here defaults to the pre-1.25 behaviour so existing
 * installs are unaffected until the user changes something.
 */
object ImmortalSettings {

  internal const val PREFS = "immortal_settings"

  // Music Assistant's WebSocket API port. MA's web server listens on 8095 by default.
  const val DEFAULT_MA_PORT = 8095

  // Weather temperature unit.
  const val UNIT_AUTO = "auto" // follow the device locale
  const val UNIT_F = "f"
  const val UNIT_C = "c"

  // Home-grid tile size.
  const val SIZE_STANDARD = "standard" // 6 columns, 88dp tiles (the original look)
  const val SIZE_LARGE = "large" // 5 columns, 110dp tiles (closer to the stock launcher)
  const val SIZE_XL = "xl" // 4 columns, 140dp tiles (for the big-screen Portal+)

  // Optional home-screen weather forecast widget, shown below the app grid.
  const val WIDGET_OFF = "off" // no forecast (default)
  const val WIDGET_HOURLY = "hourly" // hour-by-hour for the next several hours
  const val WIDGET_DAILY = "daily" // a high/low for each of the next 7 days

  // Clock format for the launcher header, screensaver, and hourly forecast labels.
  const val CLOCK_AUTO = "auto" // follow the device's 24-hour system setting (default)
  const val CLOCK_12 = "12" // force 12-hour (e.g. 1:05, 1 PM)
  const val CLOCK_24 = "24" // force 24-hour (e.g. 13:05, 13)

  data class Settings(
      val advancedSettings: Boolean = false,
      val settingsTheme: String = "light",
      val weatherUnit: String = UNIT_AUTO,
      val tileSize: String = SIZE_STANDARD,
      val weatherWidget: String = WIDGET_OFF,
      val clockFormat: String = CLOCK_AUTO,
      // Mini-player in the home header (cover art + controls), shown only while
      // something is actually playing. Defaults on — useful to everyone, unobtrusive.
      val showMiniPlayer: Boolean = true,
      // Hide the system status bar (immersive). Default on — the clean wall-frame look,
      // and what provisioning seeds; swipe from the top still reveals it transiently.
      val hideStatusBar: Boolean = true,
      // Cap the home-screen content width on large landscape displays (Portal+) instead of
      // using the whole panel. Off by default — most users want the full screen; turning it
      // on restores the centred, constrained grid.
      val constrainPageWidth: Boolean = false,
      // Multi-room audio: when this Portal is a Snapcast speaker, surface what the
      // group is playing on the now-playing card (read from the Music Assistant /
      // snapserver at [snapcastHost]). Off until configured.
      val multiRoomEnabled: Boolean = false,
      val snapcastHost: String = "",
      // Port of Music Assistant's WebSocket API on [snapcastHost]. MA's web server defaults to
      // 8095 (it rolls to the next free port if that's taken), so this is configurable.
      val maPort: Int = DEFAULT_MA_PORT,
      // Retain the existing Music Assistant username/password flow. Current servers prefer an
      // API token; provider credentials (including YouTube) belong on the MA server.
      val maUsername: String = "",
      val maPassword: String = "",
      // Appended defaults preserve existing positional construction and saved configuration.
      val maApiToken: String = "",
      // Canonical raw MA player_id, never a display name; blank leaves player selection unset.
      val maPlayerId: String = "",
      val stayInStartupApp: Boolean = false,
      // Fade + lift when a tool opens or closes (owner-approved motion). Off by default: on the
      // Portal it measured ~1 stuttering frame per close (2026-12-04), so it is the owner's choice.
      val toolsMotion: Boolean = false,
      // Today's chance of rain beside the high and low on Home's Weather card.
      val weatherRainChance: Boolean = false,
  )

  private fun prefs(c: Context) = processPrefs(c, PREFS)

  fun load(context: Context): Settings {
    val p = prefs(context)
    return Settings(
        advancedSettings = p.getBoolean("advanced_settings", false),
        settingsTheme = p.getString("settings_theme", "light") ?: "light",
        weatherUnit = p.getString("weather_unit", UNIT_AUTO) ?: UNIT_AUTO,
        tileSize = p.getString("tile_size", SIZE_STANDARD) ?: SIZE_STANDARD,
        weatherWidget = p.getString("weather_widget", WIDGET_OFF) ?: WIDGET_OFF,
        clockFormat = p.getString("clock_format", CLOCK_AUTO) ?: CLOCK_AUTO,
        showMiniPlayer = p.getBoolean("show_mini_player", true),
        hideStatusBar = p.getBoolean("hide_status_bar", true),
        constrainPageWidth = p.getBoolean("constrain_page_width", false),
        multiRoomEnabled = p.getBoolean("multiroom_enabled", false),
        snapcastHost = p.getString("snapcast_host", "") ?: "",
        maPort = p.getInt("ma_port", DEFAULT_MA_PORT),
        maUsername = p.getString("ma_username", "") ?: "",
        maPassword = p.getString("ma_password", "") ?: "",
        maApiToken = p.getString("ma_api_token", "") ?: "",
        maPlayerId = p.getString("ma_player_id", "") ?: "",
        stayInStartupApp = p.getBoolean("stay_in_startup_app", false),
        toolsMotion = p.getBoolean(TOOLS_MOTION_KEY, false),
        weatherRainChance = p.getBoolean("weather_rain_chance", false),
    )
  }

  fun setAdvancedSettings(c: Context, enabled: Boolean) =
      prefs(c).edit().putBoolean("advanced_settings", enabled).apply()

  fun setSettingsTheme(c: Context, theme: String) =
      prefs(c).edit().putString("settings_theme", theme).apply()

  private const val TOOLS_MOTION_KEY = "tools_motion"

  fun setToolsMotion(c: Context, enabled: Boolean) =
      prefs(c).edit().putBoolean(TOOLS_MOTION_KEY, enabled).apply()

  fun toolsMotion(c: Context): Boolean = prefs(c).getBoolean(TOOLS_MOTION_KEY, false)

  /** Calls [changed] when Animate Tools flips here or from the household; returns the unsubscribe. */
  fun observeToolsMotion(c: Context, changed: (Boolean) -> Unit): () -> Unit {
    val p = prefs(c)
    val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
      if (key == TOOLS_MOTION_KEY) changed(p.getBoolean(TOOLS_MOTION_KEY, false))
    }
    p.registerOnSharedPreferenceChangeListener(listener)
    return { p.unregisterOnSharedPreferenceChangeListener(listener) }
  }

  fun setStayInStartupApp(c: Context, enabled: Boolean) =
      prefs(c).edit().putBoolean("stay_in_startup_app", enabled).apply()

  fun settingsTheme(c: Context): String = prefs(c).getString("settings_theme", "light") ?: "light"
  fun advancedSettings(c: Context): Boolean = prefs(c).getBoolean("advanced_settings", false)

  /** Theme and presentation observers share the config's storage names; UI does not own them. */
  fun observePresentation(c: Context, changed: () -> Unit): () -> Unit {
    val p = prefs(c)
    val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
      if (key == "settings_theme" || key == "advanced_settings") changed()
    }
    p.registerOnSharedPreferenceChangeListener(listener)
    return { p.unregisterOnSharedPreferenceChangeListener(listener) }
  }

  /** Saved scalar rows in App appearance and Weather; unrelated connection fields stay ignored. */
  fun observeSnapshot(c: Context, changed: () -> Unit): () -> Unit =
      observeSettingsPreferenceChanges(prefs(c), setOf(
          "settings_theme", "weather_unit", "weather_widget", "weather_rain_chance", "tile_size",
          "clock_format", "show_mini_player", "hide_status_bar", "stay_in_startup_app",
      ), changed)

  /** Connection subscription owned by config; dispose when the player controller stops observing.
   *  Notifications can cover multiple keys in a registry batch: reload the immutable snapshot.
   *  Registering never writes preferences or starts a service. */
  fun observeMusicConnection(c: Context, changed: () -> Unit): () -> Unit =
      observeSettingsPreferenceChanges(prefs(c), setOf(
          "multiroom_enabled", "snapcast_host", "ma_port", "ma_username", "ma_password",
          "ma_api_token", "ma_player_id",
      ), changed)

  fun multiRoomEnabled(c: Context): Boolean = prefs(c).getBoolean("multiroom_enabled", false)

  fun snapcastHost(c: Context): String = prefs(c).getString("snapcast_host", "")?.trim() ?: ""

  fun maPort(c: Context): Int = prefs(c).getInt("ma_port", DEFAULT_MA_PORT)

  fun maUser(c: Context): String = prefs(c).getString("ma_username", "")?.trim() ?: ""

  fun maPass(c: Context): String = prefs(c).getString("ma_password", "") ?: ""

  fun maApiToken(c: Context): String = prefs(c).getString("ma_api_token", "") ?: ""

  fun maPlayerId(c: Context): String = prefs(c).getString("ma_player_id", "") ?: ""

  fun setMultiRoomEnabled(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("multiroom_enabled", on).apply()

  fun setSnapcastHost(c: Context, host: String) =
      prefs(c).edit().putString("snapcast_host", host.trim()).apply()

  fun setMaPort(c: Context, port: Int) =
      prefs(c).edit().putInt("ma_port", port.coerceIn(1, 65535)).apply()

  fun setMaUsername(c: Context, v: String) =
      prefs(c).edit().putString("ma_username", v.trim()).apply()

  fun setMaPassword(c: Context, v: String) = prefs(c).edit().putString("ma_password", v).apply()

  // Exact writes: registry specs validate input; token and player identity are never normalized.
  fun setMaApiToken(c: Context, v: String) = prefs(c).edit().putString("ma_api_token", v).apply()

  fun setMaPlayerId(c: Context, v: String) = prefs(c).edit().putString("ma_player_id", v).apply()

  fun setWeatherUnit(c: Context, unit: String) =
      prefs(c).edit().putString("weather_unit", unit).apply()

  fun setTileSize(c: Context, size: String) = prefs(c).edit().putString("tile_size", size).apply()

  fun setWeatherWidget(c: Context, mode: String) =
      prefs(c).edit().putString("weather_widget", mode).apply()

  fun setWeatherRainChance(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("weather_rain_chance", on).apply()

  fun setClockFormat(c: Context, fmt: String) =
      prefs(c).edit().putString("clock_format", fmt).apply()

  // World-clock widget: which time zones to show (ordered). Defaults to a sensible set.
  val DEFAULT_WORLD_CLOCK_ZONES =
      listOf("America/New_York", "Europe/London", "Asia/Tokyo")

  fun worldClockZones(c: Context): List<String> {
    // Defaults apply only before a selection is saved; clearing every city is intentional.
    val raw = prefs(c).getString("world_clock_zones", null) ?: return DEFAULT_WORLD_CLOCK_ZONES
    return raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
  }

  /** The clocks' custom names as [WorldClocks] encodes them; null when none was ever saved. */
  fun worldClockLabels(c: Context): String? = prefs(c).getString("world_clock_labels", null)

  /** Zones and their names in one write, so a clock never shows without its name. */
  fun setWorldClocks(c: Context, zones: List<String>, labels: String) =
      prefs(c).edit().putString("world_clock_labels", labels)
          .putString("world_clock_zones", zones.joinToString(",")).apply()

  fun setShowMiniPlayer(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("show_mini_player", on).apply()

  fun hideStatusBar(c: Context): Boolean = prefs(c).getBoolean("hide_status_bar", true)

  fun setHideStatusBar(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("hide_status_bar", on).apply()

  fun setConstrainPageWidth(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("constrain_page_width", on).apply()

  /**
   * Whether the clock should render in 24-hour form. AUTO follows the device's
   * system 24-hour setting; 12/24 force it. Reads [DateFormat.is24HourFormat] for
   * the AUTO case; see [resolve24Hour] for the pure, testable core.
   */
  fun use24HourClock(context: Context): Boolean =
      resolve24Hour(load(context).clockFormat, DateFormat.is24HourFormat(context))

  /** Pure resolution of the clock preference against the system setting. */
  fun resolve24Hour(clockFormat: String, systemIs24Hour: Boolean): Boolean =
      when (clockFormat) {
        CLOCK_24 -> true
        CLOCK_12 -> false
        else -> systemIs24Hour
      }

  /** Resolved unit for a fetch: true → Fahrenheit, false → Celsius. */
  fun useFahrenheit(context: Context): Boolean =
      when (load(context).weatherUnit) {
        UNIT_F -> true
        UNIT_C -> false
        else -> localeUsesFahrenheit()
      }

  /**
   * The handful of territories that use Fahrenheit day-to-day; everywhere else
   * gets Celsius. Pure + injectable for unit tests.
   */
  fun localeUsesFahrenheit(locale: Locale = Locale.getDefault()): Boolean =
      locale.country.uppercase(Locale.ROOT) in FAHRENHEIT_COUNTRIES

  private val FAHRENHEIT_COUNTRIES =
      setOf("US", "LR", "MM", "BS", "BZ", "KY", "PW", "FM", "MH", "PR", "GU", "VI", "AS")
}
