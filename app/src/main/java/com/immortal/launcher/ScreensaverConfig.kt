/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context

/**
 * How the frame relates to the Portal's presence-driven power policy.
 *
 *  - [ALWAYS_ON]  — pin the screen so the frame is permanent (the original wall-frame
 *    behaviour). The dream/sleep presence proxy is masked, so presence reads UNKNOWN and the
 *    music must defer to Home Assistant / a manual override.
 *  - [PRESENCE]   — don't pin: let the Portal's presence policy sleep the screen when the room
 *    empties and re-dream when someone returns. This is the shared baseline the screensaver and
 *    the music both follow (see docs/design/multi-room-audio.md → *Presence*). Confirmed on the Portal Go
 *    on battery; verify empty-room sleep on a mains Portal before making it the global default.
 */
enum class FrameMode {
  ALWAYS_ON,
  PRESENCE,
}

/**
 * User configuration for the photo-frame screensaver, persisted across restarts.
 *
 * The default source is Immortal's built-in photo feed; the user can instead point
 * the screensaver at a local folder of photos/videos — including one on a USB-C or
 * SD card plugged into the Portal (any folder reachable through the system file
 * picker) — or paste a public share link from iCloud or Google Photos. If the
 * chosen source can't be read (e.g. the drive is unplugged, the album was unshared)
 * the screensaver falls back to the default feed, so it's never blank.
 */
object ScreensaverConfig {

  internal const val PREFS = "immortal_screensaver"

  const val SOURCE_DEFAULT = "default"
  const val SOURCE_FOLDER = "folder"
  const val SOURCE_URL = "url"
  const val SOURCE_IMMICH = "immich"
  const val SOURCE_SMB = "smb"
  const val SOURCE_DAV = "dav"
  const val SOURCE_WEBURL = "weburl"
  const val FIT_FILL = "fill" // crop to fill the screen
  const val FIT_FIT = "fit" // letterbox to show the whole image

  // Preferred presentations use the bounded native stage. Saved legacy IDs retain their renderer:
  // Classic uses the original native path; Shuffle and ENGINE_MODES use the bundled WebView.
  const val MODE_SMART = "smartFrame"
  const val MODE_PORTRAITS = "portraitPair"
  const val MODE_WHOLE = "wholePhoto"
  const val MODE_GALLERY_PRINT = "galleryPrint"
  const val MODE_GALLERY_SPREAD = "gallerySpread"
  /** Split glance (StandBy-style): a clock panel beside a rounded photo card. */
  const val MODE_SPLIT_GLANCE = "splitGlance"
  /** Night clock colour that keeps photos showing, dim and warm ("Night photo"). */
  const val NIGHT_TONE_PHOTO = "photo"
  val NIGHT_TONES = listOf("warm", "red", NIGHT_TONE_PHOTO)
  const val MODE_CLASSIC = "classic"
  const val MODE_SHUFFLE = "shuffle"
  // Engine mode ids — MUST match the SS.MODES keys in assets/screensaver/modes.js.
  val ENGINE_MODES = listOf(
      "kenBurns", "diptych", "framed", "galleryWall", "push", "memories",
      "panorama", "polaroid", "mosaic", "filmstrip", "cinema", "heroSidebar")
  // Preferred styles first; all existing IDs stay selectable and valid for saved preferences.
  val MODES = listOf(MODE_SMART, MODE_PORTRAITS, MODE_WHOLE, MODE_GALLERY_PRINT,
      MODE_GALLERY_SPREAD, MODE_SPLIT_GLANCE, MODE_CLASSIC, MODE_SHUFFLE) + ENGINE_MODES
  private val PHOTO_MOTION_MODES = setOf(MODE_SMART, MODE_PORTRAITS, MODE_SPLIT_GLANCE, MODE_SHUFFLE,
      "kenBurns", "diptych", "framed", "push", "memories", "panorama", "mosaic",
      "cinema", "heroSidebar")
  fun supportsPhotoMotion(mode: String): Boolean = mode in PHOTO_MOTION_MODES

  /** Cinema letterbox is drawn for a wide screen: upright it is replaced by Panorama drift. */
  const val MODE_CINEMA = "cinema"
  const val BEST_TURNED = "Best turned · upright shows Panorama drift"

  /** A picker hint for [m] on this screen: on a compact window (the Portal Mini) Cinema is best turned. */
  fun modeHint(m: String, compact: Boolean): String = if (compact && m == MODE_CINEMA) BEST_TURNED else ""

  fun modeLabel(m: String): String = when (m) {
    MODE_SMART -> "Smart frame"
    MODE_PORTRAITS -> "Portrait pair"
    MODE_WHOLE -> "Whole photo"
    MODE_GALLERY_PRINT -> "Gallery print"
    MODE_GALLERY_SPREAD -> "Gallery spread"
    MODE_SPLIT_GLANCE -> "Split glance"
    MODE_CLASSIC -> "Classic (existing)"
    MODE_SHUFFLE -> "Shuffle - all styles (existing)"
    "kenBurns" -> "Cinematic Ken Burns (existing)"
    "diptych" -> "Orientation Diptych (existing)"
    "framed" -> "Framed Print (existing)"
    "galleryWall" -> "Living Gallery Wall (existing)"
    "push" -> "Cinematic Push (existing)"
    "memories" -> "Memories (existing)"
    "panorama" -> "Panorama Drift (existing)"
    "polaroid" -> "Polaroid Scatter (existing)"
    "mosaic" -> "Mosaic Wall (existing)"
    "filmstrip" -> "Filmstrip Coverflow (existing)"
    "cinema" -> "Cinema Letterbox (existing)"
    "heroSidebar" -> "Hero + Sidebar (existing)"
    else -> m
  }
  fun isNativeStage(mode: String): Boolean =
      mode == MODE_SMART || mode == MODE_PORTRAITS || mode == MODE_WHOLE ||
          mode == MODE_GALLERY_PRINT || mode == MODE_GALLERY_SPREAD || mode == MODE_SPLIT_GLANCE

  /** Existing engine IDs keep their WebView; Classic and the preferred styles remain native. */
  fun usesEngine(mode: String): Boolean = mode != MODE_CLASSIC && !isNativeStage(mode)

  // --- PROTOTYPE: native-engine A/B preview -------------------------------------------------
  // Renders the WebView ("engine") slideshow modes with the native [SlideshowStage] (Smart frame)
  // instead, so the owner can compare the current web engine (before) against a native renderer
  // (after) side by side before deciding to cut over. The native path has no WebView, so an
  // idle-wake → Home transition skips the ~100 ms WebView teardown that makes the web engine janky.
  //
  // Additive and OFF by default: the WebView engine stays the unchanged default, so "before" is
  // exactly today. When on, only the renderer changes — the same photos, the same clock/night/
  // tap-to-exit overlays (those are native and host-level), and the same source pipeline are used.
  //
  // Flip it on-device WITHOUT a rebuild, two ways (checked in this order):
  //   1. adb, no app UI:  adb shell settings put global portal_screensaver_native 1   (0 / absent = web)
  //   2. a SharedPreferences flag in [PREFS] (fleet / remote / test settable via [setNativeEnginePreview]).
  // The change takes effect on the next screensaver start, exactly like the other display settings.
  const val PREF_NATIVE_PREVIEW = "native_engine_preview"
  const val GLOBAL_NATIVE_PREVIEW = "portal_screensaver_native"

  /** True when the A/B override is on: WebView engine modes should render with the native stage. */
  fun nativeEnginePreview(c: Context): Boolean {
    val adb = runCatching {
      android.provider.Settings.Global.getInt(c.contentResolver, GLOBAL_NATIVE_PREVIEW, -1)
    }.getOrDefault(-1)
    return if (adb >= 0) adb == 1 else prefs(c).getBoolean(PREF_NATIVE_PREVIEW, false)
  }

  fun setNativeEnginePreview(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean(PREF_NATIVE_PREVIEW, on).apply()

  /** True when [mode] is a WebView engine mode that the A/B preview should instead render natively. */
  fun rendersEngineNatively(c: Context, mode: String): Boolean =
      usesEngine(mode) && nativeEnginePreview(c)

  /** The native [SlideshowStage] style that stands in for a WebView engine [mode] under the preview. */
  fun nativePreviewMode(mode: String): String = if (usesEngine(mode)) MODE_SMART else mode

  const val DEFAULT_INTERVAL = 30
  const val DEFAULT_ALBUM_REFRESH_MIN = 60
  // On-device media-cache storage limit, in GB (the "Storage limit" control's range). Capped at
  // 32 — the most any Portal ships with (Portal+ = 32 GB; the 10" units are 16 GB), and the
  // runtime budget is further bounded by actual free space (see MediaCache.defaultBudget).
  const val CACHE_GB_MIN = 1
  const val CACHE_GB_MAX = 32

  // Which edge the calendar widget hugs. Top of that edge either way.
  const val CAL_SIDE_LEFT = "left"
  const val CAL_SIDE_RIGHT = "right"

  // Ambient soundscape played while the screensaver is showing. All are synthesized
  // on-device (no audio assets, no streaming), so they work offline on the Portal.
  const val SOUND_OFF = "off"
  const val SOUND_RAIN = "rain"
  const val SOUND_OCEAN = "ocean"
  const val SOUND_FIREPLACE = "fireplace"
  const val SOUND_WHITE = "white"
  const val SOUND_PINK = "pink"
  const val SOUND_BROWN = "brown"
  val SOUNDSCAPES =
      listOf(SOUND_OFF, SOUND_RAIN, SOUND_OCEAN, SOUND_FIREPLACE, SOUND_WHITE, SOUND_PINK, SOUND_BROWN)
  fun soundscapeLabel(s: String): String = when (s) {
    SOUND_RAIN -> "Rain"
    SOUND_OCEAN -> "Ocean waves"
    SOUND_FIREPLACE -> "Fireplace"
    SOUND_WHITE -> "White noise"
    SOUND_PINK -> "Pink noise"
    SOUND_BROWN -> "Brown noise"
    else -> "Off"
  }

  // Online photo feeds (used when source == SOURCE_DEFAULT). All keyless.
  const val FEED_PICSUM = "picsum" // Lorem Picsum random photos (current default)
  const val FEED_MET = "met" // The Met Museum Open Access
  const val FEED_ARTIC = "artic" // Art Institute of Chicago
  const val FEED_WIKIMEDIA = "wikimedia" // Wikimedia Picture of the Day
  const val FEED_APOD = "apod" // NASA Astronomy Picture of the Day (DEMO_KEY)
  val FEEDS = listOf(FEED_PICSUM, FEED_MET, FEED_ARTIC, FEED_WIKIMEDIA, FEED_APOD)
  fun feedLabel(feed: String): String = when (feed) {
    FEED_MET -> "The Met — art"
    FEED_ARTIC -> "Art Institute of Chicago"
    FEED_WIKIMEDIA -> "Wikimedia Picture of the Day"
    FEED_APOD -> "NASA Astronomy Picture"
    else -> "Random photos (Picsum)"
  }

  data class Settings(
      // Master on/off for Immortal's photo-frame screensaver. When off, Immortal
      // stops asserting itself as the system Dream and lets the Portal sleep / lets
      // the user run their own screensaver (e.g. Home Assistant + Immich frame).
      val enabled: Boolean = true,
      val source: String = SOURCE_DEFAULT,
      val folderPath: String? = null,
      val albumUrl: String? = null,
      // Immich (self-hosted) connection. albumId/Name null = the whole library.
      val immichUrl: String? = null,
      val immichKey: String? = null,
      val immichAlbumId: String? = null,
      val immichAlbumName: String? = null,
      // SMB / network-share (NAS) connection. smbPath is the folder within the share.
      val smbHost: String? = null,
      val smbShare: String? = null,
      val smbPath: String? = null,
      val smbUser: String? = null,
      val smbPass: String? = null,
      // WebDAV: the full folder URL, with optional Basic-auth credentials.
      val davUrl: String? = null,
      val davUser: String? = null,
      val davPass: String? = null,
      // Web page: render an arbitrary URL fullscreen as the screensaver (the page supplies its
      // own clock/widgets, so Immortal's overlay is skipped). Covers Immich Kiosk, HA dashboards,
      // etc. A power-user "bring your own frame" option — not the promoted default.
      val webUrl: String? = null,
      val fit: String = FIT_FILL,
      // New installations start with Smart frame. Explicit saved legacy styles remain unchanged.
      val mode: String = MODE_SMART,
      val photoMotion: Boolean = true,
      val keepPeopleInFrame: Boolean = true,
      val intervalSec: Int = DEFAULT_INTERVAL,
      val albumRefreshMin: Int = DEFAULT_ALBUM_REFRESH_MIN,
      val shuffle: Boolean = false,
      val includeVideo: Boolean = true,
      // On-device media cache (Immich / WebDAV sources only): download each asset once and replay
      // it from local storage on every loop — transcoding videos to a screen-sized copy — instead
      // of re-fetching from the server. Off by default. [cacheBudgetGb] caps the disk it may use
      // (also bounded at runtime by free space). See MediaCache / VideoTranscoder.
      val cacheEnabled: Boolean = false,
      val cacheBudgetGb: Int = 4,
      // Calendar widget: a public iCalendar (.ics) feed link (Google "secret iCal"
      // address or an Apple iCloud public-calendar / webcal link) and how much of it
      // to show on the frame. Empty link = the widget is off.
      val calendarUrl: String? = null,
      val calendarRange: String = CalendarFeed.RANGE_DAY,
      // Show/hide the calendar widget without forgetting the link, so the user can
      // toggle it off and back on. Defaults on, so a freshly-added link shows.
      val calendarEnabled: Boolean = true,
      // Calendar widget size (0 = Small, 1 = Medium, 2 = Large) and which screen edge
      // it hugs (left/right). Defaults: medium, right — the original placement.
      val calendarSize: Int = 1,
      val calendarSide: String = CAL_SIDE_RIGHT,
      // Battery models (Portal Go) only: pause the screensaver while unplugged so
      // the device can actually sleep, instead of showing photos until empty.
      val batterySaver: Boolean = true,
      // Show the current track + album art on the frame while music is playing.
      val showNowPlaying: Boolean = true,
      // Anti-burn-in pixel-shift: slowly drift the overlay so static content (the clock) doesn't
      // brand the panel over days. On by default; can be turned off if the motion is distracting.
      val antiBurnIn: Boolean = true,
      // Whether to draw a clock face at all. Off = photos only (the now-playing card still follows
      // its own [showNowPlaying] switch). On by default.
      val facesEnabled: Boolean = true,
      // The selected clock face — a [FaceCatalog] entry id. Drives the screensaver overlay.
      val faceId: String = "immortal-classic",
      // Clock size for faces that offer size variants (0 = Small, 1 = Medium, 2 = Large). Ignored
      // by faces without variants. See [FaceCatalog].
      val faceSizeIndex: Int = 1,
      // Whether the frame is pinned on (ALWAYS_ON) or follows the Portal's presence policy
      // (PRESENCE — the shared screensaver/music baseline). Defaults to ALWAYS_ON to preserve
      // the original permanent-frame behaviour until PRESENCE is verified on mains hardware.
      val presenceMode: FrameMode = FrameMode.ALWAYS_ON,
      // Idle screen-off (off by default): minutes the screensaver runs before the
      // screen turns off. 0 = never (Immortal's always-on photo frame).
      val idleSleepMin: Int = 0,
      // Sleep timer: a one-shot countdown before sleep.
      val sleepTimerEnabled: Boolean = false,
      val sleepTimerMin: Int = 30,
      val pauseAudioOnSleep: Boolean = true,
      val closeAppOnSleep: Boolean = true,
      // Overnight screen-off (off by default): keep the screen off between two times
      // each night. Times are minutes-from-midnight (e.g. 22:00 = 1320).
      val overnightEnabled: Boolean = false,
      val overnightStartMin: Int = 22 * 60,
      val overnightEndMin: Int = 7 * 60,
      // What the overnight window shows. false = go dark (screen off). true = a dimmed flip
      // clock as a bedside clock, kept on through the window. Only meaningful when
      // [overnightEnabled].
      val overnightNightClock: Boolean = false,
      // Light sensor fallback is a no-op on models that don't expose an Android light sensor.
      val darkRoomClock: Boolean = false,
      val darkRoomLux: Int = 3,
      val nightClockBrightness: Int = 3,
      val nightClockTone: String = "warm",
      // Ambient soundscape (synthesized) played while the screensaver shows. Off by
      // default; [soundscapeVolume] is 0..100.
      val soundscape: String = SOUND_OFF,
      val soundscapeVolume: Int = 40,
      // Ambient dashboard: periodically interrupt the photos with a full-screen
      // glanceable info card (clock, weather, next event). Off by default.
      val ambientDashboard: Boolean = false,
      // Experimental: wave a hand in front of the camera to advance the photo frame
      // (Camera2 motion detection, never the gated Smart Camera SDK). Off by default;
      // no-ops without the CAMERA permission.
      val gestureWave: Boolean = false,
      // Welcome-back overlay: shown for ~3s when the screensaver first starts
      // (i.e. when presence is detected and the Portal wakes from sleep). Shows
      // a greeting, the time, and the date. Dismissed by tap or auto-fade.
      val welcomeEnabled: Boolean = true,
      // What to open when the user taps the frame to dismiss it. null = the Immortal
      // launcher (the original behaviour). Otherwise a flattened ComponentName of an
      // installed app — Home Assistant users typically point this at their HA app so a
      // tap drops them straight back into their dashboard. See [ScreensaverDismiss].
      val dismissAppComponent: String? = null,
      // Home Assistant dashboard mode. When non-null, a tap opens the HA companion app
      // (taking precedence over [dismissAppComponent]); a non-blank value is the
      // dashboard path to deep-link to (e.g. "today-home/security"), and "" opens the
      // user's default dashboard. Only offered when an HA app is installed.
      val dismissHaDashboard: String? = null,
  ) {
    /** True when the idle screen-off timeout is active. */
    val idleSleepOn: Boolean
      get() = idleSleepMin > 0
    /** True when the user has chosen a local folder for us to read. */
    val usesFolder: Boolean
      get() = source == SOURCE_FOLDER && !folderPath.isNullOrBlank()
    /** True when the user has pasted a public album share link for us to fetch. */
    val usesUrl: Boolean
      get() = source == SOURCE_URL && !albumUrl.isNullOrBlank()
    /** True when a calendar link is set, regardless of the on/off toggle. */
    val hasCalendarLink: Boolean
      get() = !calendarUrl.isNullOrBlank()
    /** True when the widget should show: a link is set AND the toggle is on. */
    val usesCalendar: Boolean
      get() = calendarEnabled && hasCalendarLink
    /** True when the user has connected an Immich server for us to pull from. */
    val usesImmich: Boolean
      get() = source == SOURCE_IMMICH && !immichUrl.isNullOrBlank() && !immichKey.isNullOrBlank()
    /** True when the user has connected an SMB network share for us to read. */
    val usesSmb: Boolean
      get() = source == SOURCE_SMB && !smbHost.isNullOrBlank() && !smbShare.isNullOrBlank()
    /** True when the user has connected a WebDAV folder for us to read. */
    val usesDav: Boolean
      get() = source == SOURCE_DAV && !davUrl.isNullOrBlank()
    /** True when the screensaver should render an arbitrary web page. */
    val usesWebUrl: Boolean
      get() = source == SOURCE_WEBURL && !webUrl.isNullOrBlank()
  }

  /** Keep the slideshow interval sane (5s … 10min). */
  fun clampInterval(sec: Int): Int = sec.coerceIn(5, 600)

  /** Keep the album refresh sane (15 min … 24h). Floor matches the settings stepper. */
  fun clampAlbumRefresh(min: Int): Int = min.coerceIn(15, 24 * 60)

  private fun prefs(c: Context) = processPrefs(c, PREFS)

  /** Calendar rows share this snapshot without observing slideshow cache and playback writes. */
  fun observeCalendarSnapshot(c: Context, changed: () -> Unit): () -> Unit =
      observeSettingsPreferenceChanges(prefs(c), setOf(
          "calendar_url", "calendar_enabled", "calendar_range", "calendar_size", "calendar_side",
      ), changed)

  fun load(context: Context): Settings {
    val p = prefs(context)
    return Settings(
        enabled = p.getBoolean("enabled", true),
        source = p.getString("source", SOURCE_DEFAULT) ?: SOURCE_DEFAULT,
        folderPath = p.getString("folder_path", null),
        albumUrl = p.getString("album_url", null),
        immichUrl = p.getString("immich_url", null),
        immichKey = p.getString("immich_key", null),
        immichAlbumId = p.getString("immich_album_id", null),
        immichAlbumName = p.getString("immich_album_name", null),
        smbHost = p.getString("smb_host", null),
        smbShare = p.getString("smb_share", null),
        smbPath = p.getString("smb_path", null),
        smbUser = p.getString("smb_user", null),
        smbPass = p.getString("smb_pass", null),
        davUrl = p.getString("dav_url", null),
        davUser = p.getString("dav_user", null),
        davPass = p.getString("dav_pass", null),
        webUrl = p.getString("web_url", null),
        fit = p.getString("fit", FIT_FILL) ?: FIT_FILL,
        mode = p.getString("mode", MODE_SMART)?.takeIf { it in MODES } ?: MODE_SMART,
        photoMotion = p.getBoolean("photo_motion", true),
        keepPeopleInFrame = p.getBoolean("keep_people_in_frame", true),
        intervalSec = clampInterval(p.getInt("interval_sec", DEFAULT_INTERVAL)),
        albumRefreshMin =
            clampAlbumRefresh(p.getInt("album_refresh_min", DEFAULT_ALBUM_REFRESH_MIN)),
        shuffle = p.getBoolean("shuffle", false),
        includeVideo = p.getBoolean("include_video", true),
        cacheEnabled = p.getBoolean("cache_enabled", false),
        cacheBudgetGb = p.getInt("cache_budget_gb", 4).coerceIn(CACHE_GB_MIN, CACHE_GB_MAX),
        calendarUrl = p.getString("calendar_url", null),
        calendarRange = CalendarFeed.clampRange(p.getString("calendar_range", CalendarFeed.RANGE_DAY)),
        calendarEnabled = p.getBoolean("calendar_enabled", true),
        calendarSize = p.getInt("calendar_size", 1).coerceIn(0, 2),
        calendarSide =
            if (p.getString("calendar_side", CAL_SIDE_RIGHT) == CAL_SIDE_LEFT) CAL_SIDE_LEFT
            else CAL_SIDE_RIGHT,
        batterySaver = p.getBoolean("battery_saver", true),
        showNowPlaying = p.getBoolean("show_now_playing", true),
        antiBurnIn = p.getBoolean("anti_burn_in", true),
        facesEnabled = p.getBoolean("faces_enabled", true),
        faceId = p.getString("face_id", "immortal-classic") ?: "immortal-classic",
        faceSizeIndex = p.getInt("face_size_index", 1),
        presenceMode =
            runCatching { FrameMode.valueOf(p.getString("presence_mode", FrameMode.ALWAYS_ON.name)!!) }
                .getOrDefault(FrameMode.ALWAYS_ON),
        idleSleepMin = p.getInt("idle_sleep_min", 0),
        sleepTimerEnabled = p.getBoolean("sleep_timer_enabled", false),
        sleepTimerMin = p.getInt("sleep_timer_min", 30),
        pauseAudioOnSleep = p.getBoolean("pause_audio_on_sleep", true),
        closeAppOnSleep = p.getBoolean("close_app_on_sleep", true),
        overnightEnabled = p.getBoolean("overnight_enabled", false),
        overnightStartMin = p.getInt("overnight_start_min", 22 * 60),
        overnightEndMin = p.getInt("overnight_end_min", 7 * 60),
        overnightNightClock = p.getBoolean("overnight_night_clock", false),
        darkRoomClock = p.getBoolean("dark_room_clock", false),
        darkRoomLux = p.getInt("dark_room_lux", 3),
        nightClockBrightness = p.getInt("night_clock_brightness", 3),
        nightClockTone = p.getString("night_clock_tone", "warm") ?: "warm",
        soundscape = p.getString("soundscape", SOUND_OFF) ?: SOUND_OFF,
        soundscapeVolume = p.getInt("soundscape_volume", 40).coerceIn(0, 100),
        ambientDashboard = p.getBoolean("ambient_dashboard", false),
        gestureWave = p.getBoolean("gesture_wave", false),
        welcomeEnabled = p.getBoolean("welcome_enabled", true),
        dismissAppComponent = p.getString("dismiss_app_component", null),
        dismissHaDashboard = p.getString("dismiss_ha_dashboard", null),
    )
  }

  fun setSoundscape(c: Context, s: String) = prefs(c).edit().putString("soundscape", s).apply()

  fun setSoundscapeVolume(c: Context, v: Int) =
      prefs(c).edit().putInt("soundscape_volume", v.coerceIn(0, 100)).apply()

  fun setAmbientDashboard(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("ambient_dashboard", on).apply()

  fun setGestureWave(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("gesture_wave", on).apply()

  /** Keep the idle timeout sane (0 = off, else 1…120 min). */
  fun clampIdle(min: Int): Int = if (min <= 0) 0 else min.coerceIn(1, 120)

  /** Minutes-from-midnight wrapped into 0…1439. */
  fun wrapMinuteOfDay(min: Int): Int = ((min % 1440) + 1440) % 1440

  fun setFolder(c: Context, path: String) =
      prefs(c).edit().putString("folder_path", path).putString("source", SOURCE_FOLDER).apply()

  fun setAlbumUrl(c: Context, url: String) =
      prefs(c).edit().putString("album_url", url.trim()).putString("source", SOURCE_URL).apply()

  /** Connect an Immich server and make it the active source (whole library by default). */
  fun setImmich(c: Context, url: String, key: String) =
      prefs(c)
          .edit()
          .putString("immich_url", ImmichSource.normalizeBase(url))
          .putString("immich_key", key.trim())
          .putString("source", SOURCE_IMMICH)
          .apply()

  /** Pick which Immich album to show; null/blank id = the whole library. */
  fun setImmichAlbum(c: Context, albumId: String?, albumName: String?) =
      prefs(c)
          .edit()
          .apply {
            if (albumId.isNullOrBlank()) {
              remove("immich_album_id")
              remove("immich_album_name")
            } else {
              putString("immich_album_id", albumId)
              putString("immich_album_name", albumName)
            }
          }
          .apply()

  /** Connect an SMB network share and make it the active source. */
  fun setSmb(c: Context, host: String, share: String, path: String, user: String, pass: String) =
      prefs(c)
          .edit()
          .putString("smb_host", host.trim())
          .putString("smb_share", share.trim())
          .putString("smb_path", path.trim())
          .putString("smb_user", user.trim())
          .putString("smb_pass", pass)
          .putString("source", SOURCE_SMB)
          .apply()

  /** Connect a WebDAV folder and make it the active source (credentials optional). */
  fun setDav(c: Context, url: String, user: String, pass: String) =
      prefs(c)
          .edit()
          .putString("dav_url", url.trim())
          .putString("dav_user", user.trim())
          .putString("dav_pass", pass)
          .putString("source", SOURCE_DAV)
          .apply()

  /** Render an arbitrary web page as the screensaver (e.g. Immich Kiosk, a dashboard). */
  fun setWebUrl(c: Context, raw: String) {
    val url = WebPageUrl.normalize(raw) ?: return
    prefs(c).edit().putString("web_url", url).putString("source", SOURCE_WEBURL).apply()
  }

  fun useDefault(c: Context) = prefs(c).edit().putString("source", SOURCE_DEFAULT).apply()

  fun setFit(c: Context, fit: String) = prefs(c).edit().putString("fit", fit).apply()

  fun setMode(c: Context, mode: String) =
      prefs(c).edit().putString("mode", if (mode in MODES) mode else MODE_SMART).apply()

  fun setPhotoMotion(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("photo_motion", on).apply()

  fun setKeepPeopleInFrame(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("keep_people_in_frame", on).apply()

  fun setInterval(c: Context, sec: Int) =
      prefs(c).edit().putInt("interval_sec", clampInterval(sec)).apply()

  fun setAlbumRefreshMin(c: Context, min: Int) =
      prefs(c).edit().putInt("album_refresh_min", clampAlbumRefresh(min)).apply()

  fun setShuffle(c: Context, on: Boolean) = prefs(c).edit().putBoolean("shuffle", on).apply()

  /** Save (or clear, when blank) the calendar feed link. */
  fun setCalendarUrl(c: Context, url: String) {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) prefs(c).edit().remove("calendar_url").apply()
    else prefs(c).edit().putString("calendar_url", trimmed).apply()
  }

  fun clearCalendarUrl(c: Context) = prefs(c).edit().remove("calendar_url").apply()

  /** Show/hide the calendar widget without clearing the saved link. */
  fun setCalendarEnabled(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("calendar_enabled", on).apply()

  /** Calendar widget size: 0 = Small, 1 = Medium, 2 = Large. */
  fun setCalendarSize(c: Context, i: Int) =
      prefs(c).edit().putInt("calendar_size", i.coerceIn(0, 2)).apply()

  /** Which edge the calendar widget hugs ([CAL_SIDE_LEFT] / [CAL_SIDE_RIGHT]). */
  fun setCalendarSide(c: Context, side: String) =
      prefs(c)
          .edit()
          .putString("calendar_side", if (side == CAL_SIDE_LEFT) CAL_SIDE_LEFT else CAL_SIDE_RIGHT)
          .apply()

  fun setCalendarRange(c: Context, range: String) =
      prefs(c).edit().putString("calendar_range", CalendarFeed.clampRange(range)).apply()

  fun setIncludeVideo(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("include_video", on).apply()

  fun setCacheEnabled(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("cache_enabled", on).apply()

  fun setCacheBudgetGb(c: Context, gb: Int) =
      prefs(c).edit().putInt("cache_budget_gb", gb.coerceIn(CACHE_GB_MIN, CACHE_GB_MAX)).apply()

  fun setBatterySaver(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("battery_saver", on).apply()

  fun setShowNowPlaying(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("show_now_playing", on).apply()

  fun setAntiBurnIn(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("anti_burn_in", on).apply()

  /** Turn the clock face on/off (off = photos only). */
  fun setFacesEnabled(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("faces_enabled", on).apply()

  /** Select a clock face by its [FaceCatalog] entry id. */
  fun setFaceId(c: Context, id: String) = prefs(c).edit().putString("face_id", id).apply()

  /** Set the clock size variant (0 = Small, 1 = Medium, 2 = Large) for faces that offer it. */
  fun setFaceSizeIndex(c: Context, i: Int) = prefs(c).edit().putInt("face_size_index", i).apply()

  fun setPresenceMode(c: Context, mode: FrameMode) =
      prefs(c).edit().putString("presence_mode", mode.name).apply()

  fun setEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean("enabled", on).apply()

  fun setIdleSleepMin(c: Context, min: Int) =
      prefs(c).edit().putInt("idle_sleep_min", clampIdle(min)).apply()

  fun setSleepTimerEnabled(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("sleep_timer_enabled", on).apply()

  fun setSleepTimerMin(c: Context, min: Int) =
      prefs(c).edit().putInt("sleep_timer_min", clampSleepTimer(min)).apply()

  fun setPauseAudioOnSleep(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("pause_audio_on_sleep", on).apply()

  fun setCloseAppOnSleep(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("close_app_on_sleep", on).apply()

  fun clampSleepTimer(min: Int): Int = min.coerceIn(1, 240)

  fun setWelcomeEnabled(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("welcome_enabled", on).apply()

  fun setOvernightEnabled(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("overnight_enabled", on).apply()

  fun setOvernightStartMin(c: Context, min: Int) =
      prefs(c).edit().putInt("overnight_start_min", wrapMinuteOfDay(min)).apply()

  fun setOvernightEndMin(c: Context, min: Int) =
      prefs(c).edit().putInt("overnight_end_min", wrapMinuteOfDay(min)).apply()

  /** Choose the overnight display: false = screen off, true = a dimmed flip night clock. */
  fun setOvernightNightClock(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("overnight_night_clock", on).apply()

  fun setDarkRoomClock(c: Context, on: Boolean) =
      prefs(c).edit().putBoolean("dark_room_clock", on).apply()
  fun setDarkRoomLux(c: Context, lux: Int) =
      prefs(c).edit().putInt("dark_room_lux", lux).apply()
  fun setNightClockBrightness(c: Context, percent: Int) =
      prefs(c).edit().putInt("night_clock_brightness", percent).apply()
  fun setNightClockTone(c: Context, tone: String) =
      prefs(c).edit().putString("night_clock_tone", tone).apply()

  // --- Dismiss target (launcher / app / Home Assistant dashboard) ---------------
  // The three are mutually exclusive, so each setter clears the others.

  /** Return to the Immortal launcher on dismiss (the default). */
  fun setDismissLauncher(c: Context) =
      prefs(c).edit().remove("dismiss_app_component").remove("dismiss_ha_dashboard").apply()

  /** Open [component] (a flattened ComponentName) when the frame is tapped to dismiss. */
  fun setDismissApp(c: Context, component: String) =
      prefs(c)
          .edit()
          .putString("dismiss_app_component", component)
          .remove("dismiss_ha_dashboard")
          .apply()

  /**
   * Open Home Assistant on dismiss. [path] is the dashboard to deep-link to (e.g.
   * "today-home/security"); blank opens the user's default dashboard.
   */
  fun setDismissHaDashboard(c: Context, path: String) =
      prefs(c)
          .edit()
          .putString("dismiss_ha_dashboard", path.trim())
          .remove("dismiss_app_component")
          .apply()
}
