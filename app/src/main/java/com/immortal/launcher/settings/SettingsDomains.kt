/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher.settings

import android.content.Context
import com.immortal.launcher.Brand
import com.immortal.launcher.CalendarPacks
import com.immortal.launcher.CalendarFeed
import com.immortal.launcher.CalendarUrlEntryActivity
import com.immortal.launcher.SunriseConfig
import com.immortal.launcher.SunriseScheduler
import com.immortal.launcher.ChimeConfig
import com.immortal.launcher.ChimeScheduler
import com.immortal.launcher.DigitalClockConfig
import com.immortal.launcher.WelcomeConfig
import com.immortal.launcher.DreamPolicy
import com.immortal.launcher.FaceCatalog
import com.immortal.launcher.FacePickerActivity
import com.immortal.launcher.ScreensaverModeActivity
import com.immortal.launcher.FleetCalendar
import com.immortal.launcher.FleetConfig
import com.immortal.launcher.FleetScreensaver
import com.immortal.launcher.FrameMode
import com.immortal.launcher.PhotoFitPolicy
import com.immortal.launcher.PhotoFramePreviewActivity
import com.immortal.launcher.ScreensaverDismiss
import com.immortal.launcher.ScreensaverDismissAppActivity
import com.immortal.launcher.ScreensaverSourcesActivity
import com.immortal.launcher.ImmortalSettings
import com.immortal.launcher.HomeDashboardConfig
import com.immortal.launcher.invalidateApprovedDashboardInventory
import com.immortal.launcher.FeatureRegistry
import com.immortal.launcher.MqttConfig
import com.immortal.launcher.MqttService
import com.immortal.launcher.MultiRoomService
import com.immortal.launcher.QuickBar
import com.immortal.launcher.QuickBarConfig
import com.immortal.launcher.ScreensaverConfig
import com.immortal.launcher.SettingsGuard
import org.json.JSONArray

/**
 * The registered settings domains — the single source of truth that the persistence façades, the
 * phone-remote PWA, and (later) the on-device settings UI all read from. Each domain binds to an
 * existing `*Config` object's getters/setters, so storage and its clamps are untouched.
 */
object SettingsDomains {

  private val screensaverSchemaSource = SettingsSnapshotSource(ScreensaverConfig::load)

  private val CAL_SIZE_LABELS = listOf("Small", "Medium", "Large")

  private fun rangeLabel(range: String): String =
      when (range) {
        CalendarFeed.RANGE_DAY -> "Day"
        CalendarFeed.RANGE_3DAY -> "3 days"
        CalendarFeed.RANGE_WEEK -> "Week"
        CalendarFeed.RANGE_AGENDA -> "Agenda"
        else -> range
      }

  /**
   * The screensaver calendar widget. Mirrors the legacy `FleetCalendar` wire format exactly: the
   * writable controls are `widgetOn` (the on/off toggle, also accepted as the legacy alias
   * `enabled`), the feed `url`, and the `range`/`size`/`side`. The remaining keys are derived,
   * read-only views the client uses to distinguish "linked but hidden" from "no link" and to warn
   * on an unfetchable feed — `enabled` (effective: link set AND toggle on), `hasLink`, `provider`,
   * `supported`, and the advertised `ranges`.
   */
  val calendar: SettingsDomain<ScreensaverConfig.Settings> =
      SettingsDomain(
          id = "calendar",
          title = "Calendar",
          load = screensaverSchemaSource::load,
          schemaSnapshotSource = screensaverSchemaSource,
          specs =
              listOf(
                  StringSpec(
                      key = "url",
                      title = "Calendar feed",
                      get = { it.calendarUrl ?: "" },
                      set = ScreensaverConfig::setCalendarUrl,
                      applyWhen = { it.isBlank() || CalendarFeed.isSupported(it) },
                      // A private feed's address is its password.
                      mask = StringMask(CalendarFeed::hint) { ScreensaverConfig.load(it).calendarUrl.orEmpty() },
                      entry = Entry.Nav(CalendarUrlEntryActivity::class.java),
                      help =
                          "One feed supplies Home and the screensaver. Use a public iCalendar (.ics) link, " +
                              "a Google secret iCal address or an Apple iCloud public-calendar link.",
                      scope = SettingScope.DEVICE,
                  ),
                  BoolSpec(
                      key = "widgetOn",
                      title = "Show on screensaver",
                      help = "Does not hide the calendar widget on Home.",
                      get = { it.calendarEnabled },
                      set = ScreensaverConfig::setCalendarEnabled,
                      aliases = listOf("enabled"),
                      visible = { _, s -> s.hasCalendarLink },
                      scope = SettingScope.HOUSEHOLD,
                  ),
                  EnumSpec(
                      key = "range",
                      title = "Events to show",
                      get = { it.calendarRange },
                      set = ScreensaverConfig::setCalendarRange,
                      options = FleetCalendar.RANGES.map { it to rangeLabel(it) },
                      visible = { _, s -> s.usesCalendar },
                      scope = SettingScope.HOUSEHOLD,
                  ),
                  IntSpec(
                      key = "size",
                      title = "Widget size",
                      get = { it.calendarSize },
                      set = ScreensaverConfig::setCalendarSize,
                      min = 0,
                      max = 2,
                      step = 1,
                      format = { CAL_SIZE_LABELS.getOrElse(it) { _ -> it.toString() } },
                      visible = { _, s -> s.usesCalendar },
                      scope = SettingScope.HOUSEHOLD,
                  ),
                  EnumSpec(
                      key = "side",
                      title = "Position",
                      get = { it.calendarSide },
                      set = ScreensaverConfig::setCalendarSide,
                      options =
                          listOf(
                              ScreensaverConfig.CAL_SIDE_LEFT to "Left",
                              ScreensaverConfig.CAL_SIDE_RIGHT to "Right"),
                      visible = { _, s -> s.usesCalendar },
                      scope = SettingScope.HOUSEHOLD,
                  ),
                  // Read-only derived views (flat-payload-only — they round-trip the legacy format).
                  DerivedSpec(key = "enabled", get = { it.usesCalendar }, scope = SettingScope.DEVICE),
                  DerivedSpec(key = "hasLink", get = { it.hasCalendarLink }, scope = SettingScope.DEVICE),
                  DerivedSpec(
                      key = "provider",
                      get = {
                        val u = it.calendarUrl.orEmpty()
                        if (u.isBlank()) "" else CalendarFeed.providerName(u)
                      },
                      scope = SettingScope.DEVICE),
                  DerivedSpec(
                      key = "supported",
                      get = {
                        val u = it.calendarUrl.orEmpty()
                        u.isNotBlank() && CalendarFeed.isSupported(u)
                      },
                      scope = SettingScope.DEVICE),
                  DerivedSpec(key = "ranges", get = { JSONArray(FleetCalendar.RANGES) }, scope = SettingScope.DEVICE),
              ),
          sections = mapOf(
              "url" to "Home & screensaver",
              "widgetOn" to "Screensaver widget",
              "range" to "Screensaver widget",
              "size" to "Screensaver widget",
              "side" to "Screensaver widget"),
          defaults = { ScreensaverConfig.Settings() },
      )

  private fun hhmm(min: Int): String = "%02d:%02d".format(min / 60, min % 60)

  /**
   * A strict [EnumSpec] coercer: accept the value only if it's one of [allowed], else skip the write.
   * For enums whose setter does NOT normalise its input (e.g. the Immortal display enums write the
   * raw string straight to prefs), so a remote push of an unrecognised value can't persist garbage
   * into a constrained field. Enums whose setter normalises (calendar range/side) keep the default
   * pass-through coercer.
   */
  private fun oneOf(vararg allowed: String): (String) -> String? = { v -> v.takeIf { it in allowed } }

  /** Short label for the active photo source, shown on the "Photo source" nav row. */
  private fun sourceLabel(s: ScreensaverConfig.Settings): String =
      when {
        s.usesImmich -> "Immich"
        s.usesSmb -> "Network share"
        s.usesDav -> "WebDAV"
        s.usesWebUrl -> "Web page"
        s.usesUrl -> "Shared album"
        s.usesFolder -> "Local folder"
        else -> "Hearthpane photos"
      }

  /**
   * The photo-frame display settings — the slice the legacy `FleetScreensaver.toJson` reports.
   * Mirrors that flat wire format exactly (16 keys). The 13 plain display controls are writable
   * specs bound to the proven `ScreensaverConfig` setters; `source`/`folderPath`/`albumUrl` are
   * read-only here because their writes flip the active source atomically and belong to the
   * credential-group apply path (migrated, with the `/remote/settings` work, in a later phase).
   *
   * NOTE: this domain's [SettingsDomain.apply] is not yet wired into `FleetScreensaver.apply`; only
   * the read side ([SettingsDomain.flatJson]) backs the façade today. When apply migrates (with the
   * `/remote/settings` work), this domain gains the credential `GroupSpec`s and an `onApplied` hook
   * lifting the route-layer side effects (FleetRoutes reaffirm + overnight reschedule).
   */
  val screensaver: SettingsDomain<ScreensaverConfig.Settings> =
      SettingsDomain(
          id = "screensaver",
          title = "Screensaver",
          load = screensaverSchemaSource::load,
          schemaSnapshotSource = screensaverSchemaSource,
          specs =
              listOf(
                  BoolSpec(
                      "enabled",
                      "Show the photo-frame screensaver",
                      get = { it.enabled },
                      set = ScreensaverConfig::setEnabled,
                      help =
                          "Turn this off to let your Portal's screen sleep on its own timer (or run " +
                              "your own screensaver). Hearthpane won't switch it back on.",
                              scope = SettingScope.HOUSEHOLD),
                  EnumSpec(
                      "mode",
                      "Screensaver style",
                      get = { it.mode },
                      set = ScreensaverConfig::setMode,
                      options = ScreensaverConfig.MODES.map { it to ScreensaverConfig.modeLabel(it) },
                      coerce = { v -> v.takeIf { it in ScreensaverConfig.MODES } },
                      help =
                          "Smart frame shows one photo with gentle motion. Portrait pair places two " +
                              "portraits together. Whole photo preserves the complete image. Gallery " +
                              "print holds the whole photo still inside a restrained matte. Gallery " +
                              "spread pairs whole portraits, with a single-photo landscape fallback. Split " +
                              "glance shows a large clock beside a photo card. Existing " +
                              "styles remain available.",
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "photo_motion",
                      "Gentle photo motion",
                      get = { it.photoMotion },
                      set = ScreensaverConfig::setPhotoMotion,
                      help = "Let photos move gently when there is room. Off keeps them still " +
                          "between photo changes. Transitions and navigation continue.",
                      visible = { _, s -> s.enabled && ScreensaverConfig.supportsPhotoMotion(s.mode) },
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "keep_people_in_frame",
                      "Keep people in frame",
                      get = { it.keepPeopleInFrame },
                      set = ScreensaverConfig::setKeepPeopleInFrame,
                      help =
                          "Keep detected faces visible throughout the photo's motion. When a safe " +
                              "crop cannot fit, show the whole photo.",
                      visible = { _, s ->
                        s.enabled && (s.mode == ScreensaverConfig.MODE_SMART ||
                            s.mode == ScreensaverConfig.MODE_PORTRAITS)
                      },
                      scope = SettingScope.HOUSEHOLD),
                  NavSpec(
                      "clockFace",
                      "Clock face",
                      value = { _, s -> FaceCatalog.entryFor(s.faceId).name },
                      activity = FacePickerActivity::class.java,
                      help =
                          "Choose how the time looks - the classic corner clock, a big centred clock, " +
                              "or the full-screen flip clock.",
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD),
                  NavSpec(
                      "photoSource",
                      "Photo source",
                      value = { _, s -> sourceLabel(s) },
                      activity = ScreensaverSourcesActivity::class.java,
                      help =
                          "Where your photos come from - the built-in feed, your own folder or a shared " +
                              "album, or a self-hosted source like Immich or a NAS.",
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD), // shared sources sync (PhotoFrameSyncSettings); folders and logins stay
                  NavSpec(
                      "dismissTarget",
                      "Open when you tap to exit",
                      value = { c, _ -> ScreensaverDismiss.chosenLabel(c)?.let { "Opens $it" } ?: "Hearthpane launcher" },
                      activity = ScreensaverDismissAppActivity::class.java,
                      help =
                          "Tapping the screensaver wakes the Portal. By default that brings you home to " +
                              "Hearthpane - or pick an app (like Home Assistant) to drop straight into.",
                      visible = { _, s -> s.enabled },
                      valueOnWorker = true,
                      scope = SettingScope.DEVICE),
                  DerivedSpec("source", get = { it.source }, scope = SettingScope.DEVICE),
                  DerivedSpec("folderPath", get = { it.folderPath ?: "" }, scope = SettingScope.DEVICE),
                  DerivedSpec("albumUrl", get = { it.albumUrl ?: "" }, scope = SettingScope.DEVICE),
                  IntSpec(
                      "albumRefreshMin",
                      "Album refresh",
                      get = { it.albumRefreshMin },
                      set = ScreensaverConfig::setAlbumRefreshMin,
                      min = 15,
                      max = 24 * 60,
                      step = 15,
                      format = { "$it min" },
                      help = "How often to re-fetch the photo list from a network album source.",
                      // Auto-managed: hidden on-device (settings-reimagining Phase 5). The default
                      // refresh cadence is fine for every album source; the phone remote can still
                      // set it. (Was network-album-only: !s.usesFolder && source != DEFAULT.)
                      visible = { _, _ -> false },
                      scope = SettingScope.HOUSEHOLD),
                  // Fit shows only for styles that honour it (PhotoFitPolicy: Smart frame, Portrait
                  // pair, Classic). Photo interval drives all renderers, so it stays visible.
                  EnumSpec(
                      "fit",
                      "Fit",
                      get = { it.fit },
                      set = ScreensaverConfig::setFit,
                      options =
                          listOf(ScreensaverConfig.FIT_FILL to "Fill", ScreensaverConfig.FIT_FIT to "Fit"),
                      coerce = { FleetScreensaver.coerceFit(it) },
                      visible = { _, s -> s.enabled && PhotoFitPolicy.honoursFit(s.mode) },
                      scope = SettingScope.HOUSEHOLD),
                  IntSpec(
                      "intervalSec",
                      "Photo interval",
                      get = { it.intervalSec },
                      set = ScreensaverConfig::setInterval,
                      min = 5,
                      max = 600,
                      step = 5,
                      asText = true,
                      format = { "${it}s" },
                      help = "Seconds between photos, from 5 to 600.",
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec("shuffle", "Shuffle", get = { it.shuffle }, set = ScreensaverConfig::setShuffle,
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "includeVideo",
                      "Play videos",
                      get = { it.includeVideo },
                      set = ScreensaverConfig::setIncludeVideo,
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD),
                  // Owner request 2026-12-02: photos added on one Portal reach the others without the phone.
                  BoolSpec(
                      "photoSync",
                      "Share photos between Portals",
                      get = { it.photoSync },
                      set = ScreensaverConfig::setPhotoSync,
                      help = "Photos added to Pictures/Immortal on one Portal, from the phone or any other way, " +
                          "are copied to your other Portals on the home Wi-Fi. Nothing leaves your home network.",
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "photoSyncDeletes",
                      "Also share deletions",
                      get = { it.photoSyncDeletes },
                      set = ScreensaverConfig::setPhotoSyncDeletes,
                      help = "When a photo is deleted on one Portal, it is removed from the others too. " +
                          "Removed photos are kept in a hidden trash for 30 days.",
                      visible = { _, s -> s.enabled && s.photoSync },
                      scope = SettingScope.HOUSEHOLD),
                  // On-device cache: only meaningful for a network source that re-fetches the same
                  // assets every loop (Immich / WebDAV / SMB). Hidden for a local folder or the built-in
                  // feed, where there's nothing to save a round-trip on.
                  BoolSpec(
                      "cacheEnabled",
                      "Store media on this device",
                      get = { it.cacheEnabled },
                      set = ScreensaverConfig::setCacheEnabled,
                      help =
                          "Downloads each photo and video from your server once, then plays it from " +
                              "this device on every loop instead of fetching it again. Videos are " +
                              "shrunk to fit the screen. The frame loads faster and your server does " +
                              "far less work; it uses some of this device's storage.",
                      visible = { _, s -> s.enabled && (s.usesImmich || s.usesDav || s.usesSmb) },
                      scope = SettingScope.DEVICE),
                  IntSpec(
                      "cacheBudgetGb",
                      "Storage limit",
                      get = { it.cacheBudgetGb },
                      set = ScreensaverConfig::setCacheBudgetGb,
                      min = ScreensaverConfig.CACHE_GB_MIN,
                      max = ScreensaverConfig.CACHE_GB_MAX,
                      step = 1,
                      format = { "$it GB" },
                      help =
                          "The most storage the saved copies may use. When it fills up, the items " +
                              "shown longest ago are removed first. Also limited by free space.",
                      // Auto-managed: hidden on-device (settings-reimagining Phase 5). The cache
                      // self-evicts oldest-first within the default budget (and free space); the
                      // phone remote can still tune it. (Was: (usesImmich||usesDav) && cacheEnabled.)
                      visible = { _, _ -> false },
                      scope = SettingScope.DEVICE),
                  BoolSpec(
                      "batterySaver",
                      "Sleep on battery when nobody's around",
                      get = { it.batterySaver },
                      set = ScreensaverConfig::setBatterySaver,
                      help =
                          "Unplugged, keep showing photos while someone's nearby and sleep when the room " +
                              "empties (saves the battery). Off: the frame stays on, on battery too.",
                      visible = { c, s -> s.enabled && DreamPolicy.hasBattery(c) },
                      scope = SettingScope.DEVICE),
                  BoolSpec(
                      "showNowPlaying",
                      "Show now playing",
                      get = { it.showNowPlaying },
                      set = ScreensaverConfig::setShowNowPlaying,
                      help = "Overlay the current track and cover art on the photo frame while music is playing.",
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD),
                  // On-by-default and auto-managed: hidden on-device (settings-reimagining Phase 5).
                  // Burn-in reduction should always be on for an always-on frame; the phone remote
                  // can still toggle it if ever needed.
                  BoolSpec(
                      "antiBurnIn",
                      "Reduce screen burn-in",
                      get = { it.antiBurnIn },
                      set = ScreensaverConfig::setAntiBurnIn,
                      visible = { _, _ -> false },
                      scope = SettingScope.HOUSEHOLD),
                  // NOTE: `showGradient` removed — FaceRenderer chooses legibility shading by
                  // presentation; Gallery uses reserved matte space. The old toggle did nothing.
                  EnumSpec(
                      "presenceMode",
                      "Power",
                      get = { it.presenceMode.name },
                      set = { c, v -> ScreensaverConfig.setPresenceMode(c, FrameMode.valueOf(v)) },
                      options =
                          listOf(
                              FrameMode.ALWAYS_ON.name to "Always on",
                              FrameMode.PRESENCE.name to "Follow presence"),
                      coerce = { FleetScreensaver.coercePresenceMode(it)?.name },
                      help =
                          "Follow presence: photos while someone's around, screen off (and multi-room " +
                              "music paused) when the room empties. Always on: a permanent frame on mains power.",
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD),
                  IntSpec(
                      "idleSleepMin",
                      "Idle screen-off",
                      get = { it.idleSleepMin },
                      set = ScreensaverConfig::setIdleSleepMin,
                      min = 0,
                      max = 120,
                      step = 5,
                      format = { if (it <= 0) "Off" else "$it min" },
                      help =
                          "After the screensaver shows this long with no touch, the screen turns off; " +
                              "tap to wake. A simple timer - it can't tell whether someone's in the room.",
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "overnightEnabled",
                      "Overnight screen-off",
                      get = { it.overnightEnabled },
                      set = ScreensaverConfig::setOvernightEnabled,
                      help = "Keep the screen off (or show a dim night clock) between two times every night.",
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD),
                  IntSpec(
                      "overnightStartMin",
                      "Off from",
                      get = { it.overnightStartMin },
                      set = ScreensaverConfig::setOvernightStartMin,
                      min = 0,
                      max = 24 * 60 - 1,
                      step = 15,
                      wrap = true,
                      timeOfDay = true,
                      format = ::hhmm,
                      visible = { _, s -> s.enabled && s.overnightEnabled },
                      scope = SettingScope.HOUSEHOLD),
                  IntSpec(
                      "overnightEndMin",
                      "Off until",
                      get = { it.overnightEndMin },
                      set = ScreensaverConfig::setOvernightEndMin,
                      min = 0,
                      max = 24 * 60 - 1,
                      step = 15,
                      wrap = true,
                      timeOfDay = true,
                      format = ::hhmm,
                      visible = { _, s -> s.enabled && s.overnightEnabled },
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "overnightNightClock",
                      "Show a dim night clock",
                      get = { it.overnightNightClock },
                      set = ScreensaverConfig::setOvernightNightClock,
                      visible = { _, s -> s.enabled && s.overnightEnabled },
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "darkRoomClock",
                      "Clock when the room is dark",
                      get = { it.darkRoomClock },
                      set = ScreensaverConfig::setDarkRoomClock,
                      help = "A dim clock replaces photos after 20 seconds of darkness. Photos resume " +
                          "when the lights return. Requires a light sensor; no camera is used.",
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD),
                  IntSpec(
                      "darkRoomLux",
                      "Darkness threshold",
                      get = { it.darkRoomLux },
                      set = ScreensaverConfig::setDarkRoomLux,
                      min = 1, max = 20, step = 1,
                      format = { "$it lux" },
                      visible = { _, s -> s.enabled && s.darkRoomClock },
                      scope = SettingScope.DEVICE),
                  IntSpec(
                      "nightClockBrightness",
                      "Night clock brightness",
                      get = { it.nightClockBrightness },
                      set = ScreensaverConfig::setNightClockBrightness,
                      min = 1, max = 15, step = 1,
                      format = { "$it%" },
                      visible = { _, s -> s.enabled &&
                          (s.darkRoomClock || (s.overnightEnabled && s.overnightNightClock)) },
                          scope = SettingScope.HOUSEHOLD),
                  EnumSpec(
                      "nightClockTone",
                      "Night clock colour",
                      get = { it.nightClockTone },
                      set = ScreensaverConfig::setNightClockTone,
                      options = listOf("warm" to "Warm", "red" to "Red",
                          ScreensaverConfig.NIGHT_TONE_PHOTO to "Night photo"),
                      coerce = { it.takeIf { value -> value in ScreensaverConfig.NIGHT_TONES } },
                      help = "Night photo keeps your photos showing, very dim and warm, with a small clock.",
                      visible = { _, s -> s.enabled &&
                          (s.darkRoomClock || (s.overnightEnabled && s.overnightNightClock)) },
                          scope = SettingScope.HOUSEHOLD),
                  // NOTE: `feed` (Photo feed picker) removed — PhotoFrameController hardcodes the
                  // built-in source chain and never read the setting. See settings-reimagining-audit.
                  BoolSpec(
                      "sleepTimerEnabled",
                      "Sleep timer",
                      get = { it.sleepTimerEnabled },
                      set = ScreensaverConfig::setSleepTimerEnabled,
                      help = "Turn the screensaver off after a set time.",
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD),
                  IntSpec(
                      "sleepTimerMin",
                      "Sleep after",
                      get = { it.sleepTimerMin },
                      set = ScreensaverConfig::setSleepTimerMin,
                      min = 1,
                      max = 240,
                      step = 5,
                      format = { "$it min" },
                      visible = { _, s -> s.enabled && s.sleepTimerEnabled },
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "pauseAudioOnSleep",
                      "Pause audio on sleep",
                      get = { it.pauseAudioOnSleep },
                      set = ScreensaverConfig::setPauseAudioOnSleep,
                      visible = { _, s -> s.enabled && s.sleepTimerEnabled },
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "closeAppOnSleep",
                      "Close app on sleep",
                      get = { it.closeAppOnSleep },
                      set = ScreensaverConfig::setCloseAppOnSleep,
                      visible = { _, s -> s.enabled && s.sleepTimerEnabled },
                      scope = SettingScope.HOUSEHOLD),
                  EnumSpec(
                      "soundscape",
                      "Ambient sound",
                      get = { it.soundscape },
                      set = ScreensaverConfig::setSoundscape,
                      options = ScreensaverConfig.SOUNDSCAPES.map { it to ScreensaverConfig.soundscapeLabel(it) },
                      coerce = { v -> v.takeIf { it in ScreensaverConfig.SOUNDSCAPES } },
                      help = "Synthesised ambient sound played while the screensaver shows.",
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD),
                  IntSpec(
                      "soundscapeVolume",
                      "Soundscape volume",
                      get = { it.soundscapeVolume },
                      set = ScreensaverConfig::setSoundscapeVolume,
                      min = 0,
                      max = 100,
                      step = 5,
                      format = { "$it%" },
                      visible = { _, s -> s.enabled && s.soundscape != ScreensaverConfig.SOUND_OFF },
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "ambientDashboard",
                      "Ambient dashboard",
                      get = { it.ambientDashboard },
                      set = ScreensaverConfig::setAmbientDashboard,
                      help = "Now and then shows the time, weather and your next event between photos. Works with Classic, " +
                          "Smart frame, Portrait pair, Whole photo, Gallery print and Gallery spread, not the other styles.",
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "gestureWave",
                      "Wave for next photo",
                      get = { it.gestureWave },
                      set = ScreensaverConfig::setGestureWave,
                      help = "Uses this Portal's camera while photos are showing. Other Portals don't change.",
                      visible = { _, s -> s.enabled },
                      // It opens this room's camera, so only someone in this room may turn it on.
                      scope = SettingScope.DEVICE,
                      feature = FeatureRegistry.WAVE_PHOTO),
                  BoolSpec(
                      "photoPlace",
                      "Show where photos were taken",
                      get = { it.photoPlace },
                      set = ScreensaverConfig::setPhotoPlace,
                      help = PHOTO_PLACE_HELP,
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.DEVICE),
                  BoolSpec(
                      "swipePhotos",
                      FeatureRegistry.SWIPE_PHOTOS.title,
                      get = { it.swipePhotos },
                      set = ScreensaverConfig::setSwipePhotos,
                      help = "The photo follows your finger and the next or previous one slides in. A light brush " +
                          "changes nothing, and a tap still leaves the photos. In Smart frame, Portrait pair, Whole " +
                          "photo and the Gallery styles the photo gives a little, then the next one fades in.",
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.DEVICE,
                      feature = FeatureRegistry.SWIPE_PHOTOS),
                  BoolSpec(
                      "photoDate",
                      FeatureRegistry.PHOTO_DATE.title,
                      get = { it.photoDate },
                      set = ScreensaverConfig::setPhotoDate,
                      help = "A small line with the day the photo was taken, from the camera's own record in the photo. " +
                          "Photos without one, such as most shared album photos, show no date. Where it was taken " +
                          "has its own switch.",
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.DEVICE,
                      feature = FeatureRegistry.PHOTO_DATE),
                  BoolSpec(
                      "largeWeather",
                      FeatureRegistry.LARGE_WEATHER.title,
                      get = { it.largeWeather },
                      set = ScreensaverConfig::setLargeWeather,
                      help = "The temperature in large type with today's high and low, on the " + Brand.NAME +
                          " clock face, the one that shows the weather. Split glance keeps its size and adds the high and low. The place is the one in " +
                          "Widgets & Calendar › Weather.",
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.DEVICE,
                      feature = FeatureRegistry.LARGE_WEATHER),
                  BoolSpec(
                      "welcomeEnabled",
                      "Welcome screen",
                      get = { it.welcomeEnabled },
                      set = ScreensaverConfig::setWelcomeEnabled,
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD),
              ),
          sections =
              mapOf(
                  "albumRefreshMin" to "Display",
                  "fit" to "Display",
                  "intervalSec" to "Display",
                  "shuffle" to "Display",
                  "includeVideo" to "Display",
                  "photoSync" to "Display",
                  "photoSyncDeletes" to "Display",
                  "showNowPlaying" to "Display",
                  "antiBurnIn" to "Display",
                  "ambientDashboard" to "Display",
                  "gestureWave" to "Display",
                  "photoPlace" to "Display",
                  "swipePhotos" to "Display",
                  "photoDate" to "Display",
                  "largeWeather" to "Display",
                  "welcomeEnabled" to "Display",
                  "batterySaver" to "Power & sleep",
                  "presenceMode" to "Power & sleep",
                  "idleSleepMin" to "Power & sleep",
                  "overnightEnabled" to "Power & sleep",
                  "overnightStartMin" to "Power & sleep",
                  "overnightEndMin" to "Power & sleep",
                  "overnightNightClock" to "Power & sleep",
                  "darkRoomClock" to "Power & sleep",
                  "darkRoomLux" to "Power & sleep",
                  "nightClockBrightness" to "Power & sleep",
                  "nightClockTone" to "Power & sleep",
                  "sleepTimerEnabled" to "Sleep timer",
                  "sleepTimerMin" to "Sleep timer",
                  "pauseAudioOnSleep" to "Sleep timer",
                  "closeAppOnSleep" to "Sleep timer",
                  "soundscape" to "Audio",
                  "soundscapeVolume" to "Audio"),
          defaults = { ScreensaverConfig.Settings() },
          // The screensaver's post-apply side effects, lifted from the route layer (the same
          // reaffirm + overnight reschedule that `RemoteRoutes.applyConfig` / `FleetRoutes` run).
          // Fires once per /remote/settings batch; the legacy /screensaver and /remote/sources
          // routes keep their own reaffirm, so there's no double-fire.
          onApplied = { c, keys -> SettingsGuard.afterScreensaverApply(c, keys) },
      )

  /**
   * Immortal's own launcher preferences ([ImmortalSettings]). The multi-room fields gate on the
   * master toggle. `hideStatusBar` re-applies the immersive policy; the multi-room fields resync
   * the Snapcast/MA bridge — the same side effects the on-device screen runs.
   */
  val immortal: SettingsDomain<ImmortalSettings.Settings> =
      SettingsDomain(
          id = "immortal",
          title = Brand.NAME,
          load = ImmortalSettings::load,
          specs =
              listOf(
                  BoolSpec(
                      "advancedSettings",
                      "Advanced settings",
                      get = { it.advancedSettings },
                      set = ImmortalSettings::setAdvancedSettings,
                      help = "Show technical connections, automation and diagnostics.",
                      scope = SettingScope.HOUSEHOLD),
                  EnumSpec(
                      "settingsTheme",
                      "Appearance",
                      get = { it.settingsTheme },
                      set = ImmortalSettings::setSettingsTheme,
                      options = listOf("light" to "Light", "dark" to "Dark"),
                      coerce = oneOf("light", "dark"),
                      scope = SettingScope.HOUSEHOLD),
                  EnumSpec(
                      "weatherUnit",
                      "Temperature unit",
                      get = { it.weatherUnit },
                      set = ImmortalSettings::setWeatherUnit,
                      options =
                          listOf(
                              ImmortalSettings.UNIT_AUTO to "Auto",
                              ImmortalSettings.UNIT_F to "Fahrenheit",
                              ImmortalSettings.UNIT_C to "Celsius"),
                      coerce = oneOf(ImmortalSettings.UNIT_AUTO, ImmortalSettings.UNIT_F, ImmortalSettings.UNIT_C),
                      help = "Auto follows your Portal's language & region setting.",
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "toolsMotion",
                      "Animate Tools",
                      get = { it.toolsMotion },
                      set = ImmortalSettings::setToolsMotion,
                      help = "Fade tools in and out. Smoother to look at, but can stutter on this Portal.",
                      scope = SettingScope.HOUSEHOLD),
                  EnumSpec(
                      "tileSize",
                      "App tile size",
                      get = { it.tileSize },
                      set = ImmortalSettings::setTileSize,
                      options =
                          listOf(
                              ImmortalSettings.SIZE_STANDARD to "Standard",
                              ImmortalSettings.SIZE_LARGE to "Large",
                              ImmortalSettings.SIZE_XL to "XL"),
                      coerce = oneOf(ImmortalSettings.SIZE_STANDARD, ImmortalSettings.SIZE_LARGE, ImmortalSettings.SIZE_XL),
                      help = "Large is closer to the stock Portal launcher.",
                      scope = SettingScope.HOUSEHOLD),
                  EnumSpec(
                      "weatherWidget",
                      "Weather widget",
                      get = { it.weatherWidget },
                      set = ImmortalSettings::setWeatherWidget,
                      options =
                          listOf(
                              ImmortalSettings.WIDGET_OFF to "Off",
                              ImmortalSettings.WIDGET_HOURLY to "Hourly",
                              ImmortalSettings.WIDGET_DAILY to "Daily"),
                      coerce = oneOf(ImmortalSettings.WIDGET_OFF, ImmortalSettings.WIDGET_HOURLY, ImmortalSettings.WIDGET_DAILY),
                      help = "Show a forecast below your apps. Off by default.",
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "weatherRainChance",
                      FeatureRegistry.RAIN_CHANCE.title,
                      get = { it.weatherRainChance },
                      set = ImmortalSettings::setWeatherRainChance,
                      help = "Today's highest chance of rain, beside the high and low on Home's Weather card. A card " +
                          "too small for it, or a forecast without one, shows none.",
                      scope = SettingScope.DEVICE,
                      feature = FeatureRegistry.RAIN_CHANCE),
                  EnumSpec(
                      "clockFormat",
                      "Clock",
                      get = { it.clockFormat },
                      set = ImmortalSettings::setClockFormat,
                      options =
                          listOf(
                              ImmortalSettings.CLOCK_AUTO to "Auto",
                              ImmortalSettings.CLOCK_12 to "12-hour",
                              ImmortalSettings.CLOCK_24 to "24-hour"),
                      coerce = oneOf(ImmortalSettings.CLOCK_AUTO, ImmortalSettings.CLOCK_12, ImmortalSettings.CLOCK_24),
                      help =
                          "Applies to the home screen, screensaver and forecast. Auto follows your Portal's system setting.",
                          scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "showMiniPlayer",
                      "Now-playing mini-player",
                      get = { it.showMiniPlayer },
                      set = ImmortalSettings::setShowMiniPlayer,
                      help =
                          "Show the current track, cover art and controls in the header while music is playing.",
                          scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "hideStatusBar",
                      "Hide status bar",
                      get = { it.hideStatusBar },
                      set = ImmortalSettings::setHideStatusBar,
                      help =
                          "Hidden by default for a cleaner full-screen look. Swipe down from the top to reveal it briefly.",
                          scope = SettingScope.HOUSEHOLD),
                   BoolSpec(
                       "stayInStartupApp",
                       "Stay in startup app",
                       get = { it.stayInStartupApp },
                       set = ImmortalSettings::setStayInStartupApp,
                       help = "After reboot, keep the last app that launches on screen. " +
                           "Off returns to Hearthpane. Takes effect at the next reboot.",
                           scope = SettingScope.DEVICE),
                   // NOTE: `constrainPageWidth` removed — no consumer ever read it. See audit.
                  BoolSpec(
                      "multiRoomEnabled",
                      "Multi-room audio",
                      get = { it.multiRoomEnabled },
                      set = ImmortalSettings::setMultiRoomEnabled,
                      scope = SettingScope.HOUSEHOLD),
                  StringSpec(
                      "snapcastHost",
                      "Snapcast host",
                      get = { it.snapcastHost },
                      set = ImmortalSettings::setSnapcastHost,
                      visible = { _, s -> s.multiRoomEnabled },
                      scope = SettingScope.HOUSEHOLD),
                  IntSpec(
                      "maPort",
                      "Music Assistant port",
                      get = { it.maPort },
                      set = ImmortalSettings::setMaPort,
                      min = 1,
                      max = 65535,
                      asText = true,
                      help = "Music Assistant's web server port — 8095 by default.",
                      visible = { _, s -> s.multiRoomEnabled },
                      scope = SettingScope.HOUSEHOLD),
                  StringSpec(
                      "maUsername",
                      "Music Assistant user",
                      get = { it.maUsername },
                      set = ImmortalSettings::setMaUsername,
                      visible = { _, _ -> false },
                      scope = SettingScope.DEVICE),
                  StringSpec(
                      "maPassword",
                      "Music Assistant password",
                      get = { it.maPassword },
                      set = ImmortalSettings::setMaPassword,
                      secret = true,
                      visible = { _, _ -> false },
                      scope = SettingScope.DEVICE_SECRET),
                  StringSpec(
                      "maApiToken",
                      "Music Assistant API token",
                      get = { it.maApiToken },
                      set = ImmortalSettings::setMaApiToken,
                      secret = true,
                      applyWhen = { it.length <= 4096 && it.isNotEmpty() && it.all { ch -> ch in '!'..'~' } },
                      help = "API tokens are required for this Music Assistant connection. Enter up to " +
                          "4096 printable ASCII characters without spaces. Leave blank to keep the saved token. " +
                          "YouTube and other music-provider credentials stay on your Music Assistant server.",
                      visible = { _, s -> s.multiRoomEnabled },
                      scope = SettingScope.DEVICE_SECRET),
                  StringSpec(
                      "maPlayerId",
                      "Music Assistant player ID",
                      get = { it.maPlayerId },
                      set = ImmortalSettings::setMaPlayerId,
                      applyWhen = { it.isEmpty() || (it.length <= 256 && it.isNotBlank() &&
                          it.all { ch -> ch in ' '..'~' }) },
                      help = "Use the raw Music Assistant player_id, not its display name. Enter up to " +
                          "256 printable ASCII characters, or leave blank for no explicit player selection.",
                      visible = { _, s -> s.multiRoomEnabled },
                      scope = SettingScope.DEVICE),
              ),
          sections =
              mapOf(
                  "weatherUnit" to "Weather",
                  "weatherWidget" to "Weather",
                  "weatherRainChance" to "Weather",
                  "tileSize" to "Home screen",
                  "showMiniPlayer" to "Home screen",
                  "hideStatusBar" to "Home screen",
                  "clockFormat" to "Clock",
                   "stayInStartupApp" to "Startup",
                  "multiRoomEnabled" to "Audio",
                  "snapcastHost" to "Audio",
                  "maPort" to "Audio",
                  "maUsername" to "Audio",
                  "maPassword" to "Audio",
                  "maApiToken" to "Audio",
                  "maPlayerId" to "Audio"),
          defaults = { ImmortalSettings.Settings() },
          onApplied = { c, keys ->
            if ("hideStatusBar" in keys) SettingsGuard.applyStatusBar(c)
            if (keys.any { it in setOf("multiRoomEnabled", "snapcastHost", "maPort", "maUsername", "maPassword",
                    "maApiToken", "maPlayerId") })
                MultiRoomService.sync(c)
          },
      )

  /**
   * The Home Assistant MQTT publisher ([MqttConfig]). Uses the Context itself as the snapshot
   * (this config has no aggregate `Settings`); the broker fields gate on the master toggle, and
   * cert validation on TLS. [SettingsDomain.explicitApply] = batch so a future on-device renderer
   * doesn't reconnect the broker per keystroke; each apply resyncs the service once.
   *
   * WARNING — Context-as-snapshot: because the snapshot is the Context (live reads), it never
   * "changes" on apply, so rendering this domain through the on-device [com.immortal.launcher.SettingsRows] would NOT
   * recompose after a toggle (the value updates on disk but Compose sees no state change). It's
   * served on-device by the bespoke `MqttScreen` (which holds its own `mutableStateOf`); only the
   * remote renders it generically. Give it a real snapshot `Settings` before pointing `SettingsRows`
   * at it.
   */
  val mqtt: SettingsDomain<Context> =
      SettingsDomain(
          id = "mqtt",
          title = "Home Assistant (MQTT)",
          load = { it },
          explicitApply = true,
          specs =
              listOf(
                  BoolSpec("enabled", "Publish to MQTT", get = { MqttConfig.isEnabled(it) }, set = MqttConfig::setEnabled, scope = SettingScope.DEVICE),
                  StringSpec(
                      "host",
                      "Broker host",
                      get = { MqttConfig.host(it) },
                      set = MqttConfig::setHost,
                      visible = { c, _ -> MqttConfig.isEnabled(c) },
                      scope = SettingScope.DEVICE),
                  IntSpec(
                      "port",
                      "Port",
                      get = { MqttConfig.port(it) },
                      set = MqttConfig::setPort,
                      min = 1,
                      max = 65535,
                      asText = true,
                      visible = { c, _ -> MqttConfig.isEnabled(c) },
                      scope = SettingScope.DEVICE),
                  StringSpec(
                      "username",
                      "Username",
                      get = { MqttConfig.username(it) },
                      set = MqttConfig::setUsername,
                      visible = { c, _ -> MqttConfig.isEnabled(c) },
                      scope = SettingScope.DEVICE),
                  StringSpec(
                      "password",
                      "Password",
                      get = { MqttConfig.password(it) },
                      set = MqttConfig::setPassword,
                      secret = true,
                      visible = { c, _ -> MqttConfig.isEnabled(c) },
                      scope = SettingScope.DEVICE_SECRET),
                  BoolSpec(
                      "useTls",
                      "Use TLS",
                      get = { MqttConfig.useTls(it) },
                      set = MqttConfig::setUseTls,
                      visible = { c, _ -> MqttConfig.isEnabled(c) },
                      scope = SettingScope.DEVICE),
                  BoolSpec(
                      "extraEntities",
                      FeatureRegistry.HOME_ASSISTANT_EXTRAS.title,
                      get = { MqttConfig.extraEntities(it) },
                      set = MqttConfig::setExtraEntities,
                      help = "Adds volume, speaker mute, microphone mute (read-only) and this Portal's room " +
                          "sensors, such as light, to Home Assistant.",
                      visible = { c, _ -> MqttConfig.isEnabled(c) },
                      scope = SettingScope.DEVICE,
                      feature = FeatureRegistry.HOME_ASSISTANT_EXTRAS),
                  // On-by-default and auto-managed: hidden on-device (settings-reimagining Phase 5).
                  // Certificate validation should stay on; the phone remote can still turn it off
                  // for a self-signed broker. (Was: isEnabled && useTls.)
                  BoolSpec(
                      "validateCert",
                      "Validate certificate",
                      get = { MqttConfig.validateCert(it) },
                      set = MqttConfig::setValidateCert,
                      visible = { _, _ -> false },
                      scope = SettingScope.DEVICE),
              ),
          sections =
              mapOf(
                  "host" to "Broker",
                  "port" to "Broker",
                  "username" to "Broker",
                  "password" to "Broker",
                  "useTls" to "Security",
                  "validateCert" to "Security"),
          onApplied = { c, keys ->
            // TLS<->port convenience hop, lifted out of the bespoke on-device screen so the phone
            // remote gets it too (it didn't before — a real drift): flipping TLS moves the port to
            // the conventional default IF the user left it on the other mode's default.
            if ("useTls" in keys) {
              val tls = MqttConfig.useTls(c)
              val port = MqttConfig.port(c)
              if (tls && port == MqttConfig.DEFAULT_PORT) MqttConfig.setPort(c, MqttConfig.DEFAULT_TLS_PORT)
              else if (!tls && port == MqttConfig.DEFAULT_TLS_PORT) MqttConfig.setPort(c, MqttConfig.DEFAULT_PORT)
            }
            MqttService.sync(c)
          },
      )

  /**
   * The floating quick-button cluster ([QuickBarConfig]). Backed by an immutable
   * [QuickBarConfig.Settings] snapshot, so both the phone remote AND the on-device `QuickButtonsSection`
   * render it through the generic pipeline ([com.immortal.launcher.SettingsRows]) — one definition, no bespoke duplicate.
   */
  val quickbar: SettingsDomain<QuickBarConfig.Settings> =
      SettingsDomain(
          id = "quickbar",
          title = "Quick buttons",
          load = QuickBarConfig::load,
          specs =
              listOf(
                  BoolSpec(
                      "enabled",
                      "App-switcher button",
                      get = { it.enabled },
                      set = QuickBarConfig::setEnabled,
                      help = "A centered button at the top that opens your recent apps to switch between them.",
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "alwaysShow",
                      "Always show",
                      get = { it.alwaysShow },
                      set = QuickBarConfig::setAlwaysShow,
                      help = "On: always visible. Off: only while the system top bar is revealed.",
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD),
              ),
          defaults = { QuickBarConfig.Settings() },
          onApplied = { c, _ ->
            SettingsGuard.reconcileBarWatch(c)
            QuickBar.applyConfig()
          },
      )

  /**
   * Device identity. One control: the Portal's display name, shown in the phone remote's device
   * switcher and used as the Home Assistant device name. HA `unique_id` and the MQTT topic path key
   * off a separate stable device id ([MqttConfig.deviceId]), so renaming is cosmetic and safe.
   * Bound to [FleetConfig], whose setter also rewrites the shell-readable fleet manifest.
   */
  val fleet: SettingsDomain<FleetConfig.NameSettings> =
      SettingsDomain(
          id = "fleet",
          title = "Device",
          load = { FleetConfig.loadName(it) },
          specs =
              listOf(
                  StringSpec(
                      "name",
                      "Device name",
                      get = { it.name },
                      // Trim surrounding whitespace before storing. Any printable characters are
                      // allowed (HA device name and the mDNS service name tolerate them).
                      set = { c, v -> FleetConfig.setName(c, v.trim()) },
                      // Reject blank or over-long names; the trimmed form must be 1..48 chars.
                      applyWhen = { it.trim().length in 1..48 },
                      help = "Shown in the phone remote and in Home Assistant.",
                      scope = SettingScope.DEVICE,
                  ),
              ),
      )

  /** Every registered domain. */
  /**
   * Gentle ambient audio cues — hourly chime, spoken time, golden-hour tone, "ping the other room"
   * volume, and quiet hours ([ChimeConfig]). All off by default; nothing plays inside the quiet
   * window. The TTS voice picker ([ChimeConfig.Settings.spokenVoice]) lives in the bespoke
   * [ChimeSettingsActivity] because it enumerates installed engine voices. Its stored identity is
   * registered here for the shared writer and validation; the generic UI must not render a raw
   * voice-ID text field alongside that chooser.
   *
   * Scheduling side effects (re-arm the alarms) go in [onApplied], fired once per batch — not inline
   * per toggle — so the phone-remote path re-arms too, not just the on-device screen.
   */
  val chime: SettingsDomain<ChimeConfig.Settings> =
      SettingsDomain(
          id = "chime",
          title = "Sounds",
          load = ChimeConfig::load,
          specs =
              listOf(
                  BoolSpec(
                      "hourlyChimeOn",
                      "Hourly chime",
                      get = { it.hourlyChimeOn },
                      set = ChimeConfig::setHourlyChime,
                      help = "A soft chime on the hour.",
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "spokenTimeOn",
                      "Spoken time",
                      get = { it.spokenTimeOn },
                      set = ChimeConfig::setSpokenTime,
                      help = "Spoken time on the hour (\"It's three o'clock\"), via TTS.",
                      scope = SettingScope.HOUSEHOLD),
                  StringSpec(
                      "spokenVoice",
                      "Spoken-time voice",
                      get = { it.spokenVoice },
                      set = ChimeConfig::setSpokenVoice,
                      // Presentation belongs to the installed-voice chooser, not free-text entry.
                      visible = { _, _ -> false },
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "goldenHourOn",
                      "Golden-hour tone",
                      get = { it.goldenHourOn },
                      set = ChimeConfig::setGoldenHour,
                      help = "A sound at sunrise and sunset.",
                      scope = SettingScope.HOUSEHOLD),
                  IntSpec(
                      "sunriseVariant",
                      "Sunrise sound",
                      get = { it.sunriseVariant },
                      set = ChimeConfig::setSunriseVariant,
                      min = 0,
                      max = 1,
                      step = 1,
                      format = { if (it == 0) "Morning" else "Rooster" },
                      visible = { _, s -> s.goldenHourOn },
                      scope = SettingScope.HOUSEHOLD),
                  // One shared volume for every cue (consolidated from four per-cue volumes,
                  // settings-reimagining Phase 8). Shown whenever any audible cue is on; the ping
                  // ring also uses it, so it's shown regardless once cues exist.
                  IntSpec(
                      "volume",
                      "Volume",
                      get = { it.volume },
                      set = ChimeConfig::setVolume,
                      min = 0,
                      max = 100,
                      step = 10,
                      format = { "$it%" },
                      help = "Playback volume for chimes, spoken time, the golden-hour tone, and the room ping.",
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "quietHoursOn",
                      "Quiet hours",
                      get = { it.quietHoursOn },
                      set = ChimeConfig::setQuietHours,
                      help = "Silence scheduled sounds within this window. If the start and end times match, " +
                          "no sounds are silenced.",
                          scope = SettingScope.HOUSEHOLD),
                  IntSpec(
                      "quietStartMin",
                      "Quiet from",
                      get = { it.quietStartMin },
                      set = ChimeConfig::setQuietStart,
                      min = 0,
                      max = 24 * 60 - 1,
                      step = 30,
                      wrap = true,
                      timeOfDay = true,
                      format = ::hhmm,
                      visible = { _, s -> s.quietHoursOn },
                      scope = SettingScope.HOUSEHOLD),
                  IntSpec(
                      "quietEndMin",
                      "Quiet until",
                      get = { it.quietEndMin },
                      set = ChimeConfig::setQuietEnd,
                      min = 0,
                      max = 24 * 60 - 1,
                      step = 30,
                      wrap = true,
                      timeOfDay = true,
                      format = ::hhmm,
                      visible = { _, s -> s.quietHoursOn },
                      scope = SettingScope.HOUSEHOLD),
              ),
          sections =
              mapOf(
                  "sunriseVariant" to "Golden hour",
                  "volume" to "Volume",
                  "quietHoursOn" to "Quiet hours",
                  "quietStartMin" to "Quiet hours",
                  "quietEndMin" to "Quiet hours"),
          defaults = { ChimeConfig.Settings() },
          onApplied = { c, keys ->
            if (keys.any {
                  it in setOf(
                      "hourlyChimeOn", "spokenTimeOn", "goldenHourOn", "quietHoursOn", "quietStartMin", "quietEndMin")
                })
                ChimeScheduler.reschedule(c)
          },
      )

  /**
   * Sunrise alarm / wake light ([SunriseConfig]). At the set time on the chosen days, the screen
   * brightens gradually, optionally finishing with a chime. The scalar fields (enabled, hour,
   * minute, ramp minutes, chime) are registry specs; the `days` Set<Int> (which days of the week)
   * is managed by the bespoke day-picker in [SunriseSettingsActivity] — the registry models scalars,
   * not sets. Rescheduling ([SunriseScheduler.reschedule]) goes in [onApplied], fired once per batch.
   */
  val sunrise: SettingsDomain<SunriseConfig.Config> =
      SettingsDomain(
          id = "sunrise",
          title = "Sunrise alarm",
          load = SunriseConfig::load,
          specs =
              listOf(
                  BoolSpec(
                      "enabled",
                      "Sunrise alarm",
                      get = { it.enabled },
                      set = SunriseConfig::setEnabled,
                      help = "Wake to a gradual screen-brightening ramp, optionally finishing with a chime.",
                      scope = SettingScope.DEVICE),
                  IntSpec(
                      "hour",
                      "Hour",
                      get = { it.hour },
                      set = SunriseConfig::setHour,
                      min = 0,
                      max = 23,
                      step = 1,
                      format = { "%02d:00".format(it) },
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.DEVICE),
                  IntSpec(
                      "minute",
                      "Minute",
                      get = { it.minute },
                      set = SunriseConfig::setMinute,
                      min = 0,
                      max = 59,
                      step = 5,
                      format = { ":%02d".format(it) },
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.DEVICE),
                  IntSpec(
                      "rampMinutes",
                      "Ramp minutes",
                      get = { it.rampMinutes },
                      set = SunriseConfig::setRampMinutes,
                      min = 1,
                      max = 60,
                      step = 5,
                      format = { "$it min" },
                      help = "How long the screen takes to brighten from ember to full daylight.",
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.DEVICE),
                  BoolSpec(
                      "chime",
                      "Chime at end",
                      get = { it.chime },
                      set = SunriseConfig::setChime,
                      help = "Finish the ramp with a soft chime crescendo.",
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.DEVICE),
              ),
          sections =
              mapOf(
                  "hour" to "Time",
                  "minute" to "Time",
                  "rampMinutes" to "Ramp",
                  "chime" to "Ramp"),
          defaults = { SunriseConfig.Config(false, 7, 0, 20, true, setOf(2, 3, 4, 5, 6)) },
          onApplied = { c, _ -> SunriseScheduler.reschedule(c) },
      )

  /**
   * The digital clock screensaver ([DigitalClockConfig]). When enabled, it replaces the photo-frame
   * dream with a large customisable clock (style, color, font, size, layout, background, glow, date,
   * seconds). The enum setters write the raw string straight to prefs (no normalising), so each
   * [EnumSpec] carries a strict [EnumSpec.coerce] that rejects an unrecognised value — matching the
   * Immortal display-enum pattern.
   *
   * Toggling [DigitalClockConfig.Settings.enabled] switches the active Dream between
   * [DigitalClockDreamService] and [PhotoDreamService]; that side effect lives in [onApplied]
   * (reaffirm the dream once per batch) rather than inline in the setter or the Activity.
   */
  val digitalclock: SettingsDomain<DigitalClockConfig.Settings> =
      SettingsDomain(
          id = "digitalclock",
          title = "Clock",
          load = DigitalClockConfig::load,
          specs =
              listOf(
                  BoolSpec(
                      "enabled",
                      "Digital clock",
                      get = { it.enabled },
                      set = DigitalClockConfig::setEnabled,
                      help = "Use a large clock instead of the photo frame screensaver.",
                      scope = SettingScope.HOUSEHOLD),
                  EnumSpec(
                      "style",
                      "Clock style",
                      get = { it.style },
                      set = DigitalClockConfig::setStyle,
                      options =
                          listOf(
                              DigitalClockConfig.STYLE_CLASSIC to "Classic",
                              DigitalClockConfig.STYLE_FLIP to "Flip",
                              DigitalClockConfig.STYLE_BOLD to "Bold",
                              DigitalClockConfig.STYLE_NEON to "Neon",
                              DigitalClockConfig.STYLE_SEGMENT to "Segment",
                              DigitalClockConfig.STYLE_ANALOG to "Analog"),
                      coerce = oneOf(
                          DigitalClockConfig.STYLE_CLASSIC, DigitalClockConfig.STYLE_FLIP,
                          DigitalClockConfig.STYLE_BOLD, DigitalClockConfig.STYLE_NEON,
                          DigitalClockConfig.STYLE_SEGMENT, DigitalClockConfig.STYLE_ANALOG),
                      visible = { _, _ -> false },
                      scope = SettingScope.HOUSEHOLD), // superseded by the face preset on-device
                  // One curated "face" preset replaces the raw style/font/color/glow enums on-device
                  // (settings-reimagining Phase 8b). Selecting a face writes all four together via
                  // setFace; the value is derived from the stored style via faceOf. The raw enums stay
                  // as hidden specs below (visible=false) so the phone remote can still set them and
                  // existing values keep working.
                  EnumSpec(
                      "face",
                      "Clock face",
                      get = { DigitalClockConfig.faceOf(it) },
                      set = DigitalClockConfig::setFace,
                      options = DigitalClockConfig.FACES.map { it.id to it.label },
                      coerce = oneOf(*DigitalClockConfig.FACES.map { it.id }.toTypedArray()),
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD),
                  EnumSpec(
                      "color",
                      "Color",
                      get = { it.color },
                      set = DigitalClockConfig::setColor,
                      options =
                          listOf(
                              DigitalClockConfig.COLOR_WHITE to "White",
                              DigitalClockConfig.COLOR_RED to "Red",
                              DigitalClockConfig.COLOR_GREEN to "Green",
                              DigitalClockConfig.COLOR_BLUE to "Blue",
                              DigitalClockConfig.COLOR_YELLOW to "Yellow",
                              DigitalClockConfig.COLOR_CYAN to "Cyan",
                              DigitalClockConfig.COLOR_PINK to "Pink",
                              DigitalClockConfig.COLOR_ORANGE to "Orange"),
                      coerce = oneOf(
                          DigitalClockConfig.COLOR_WHITE, DigitalClockConfig.COLOR_RED,
                          DigitalClockConfig.COLOR_GREEN, DigitalClockConfig.COLOR_BLUE,
                          DigitalClockConfig.COLOR_YELLOW, DigitalClockConfig.COLOR_CYAN,
                          DigitalClockConfig.COLOR_PINK, DigitalClockConfig.COLOR_ORANGE),
                      visible = { _, _ -> false },
                      scope = SettingScope.HOUSEHOLD), // folded into the face preset on-device
                  EnumSpec(
                      "font",
                      "Font",
                      get = { it.font },
                      set = DigitalClockConfig::setFont,
                      options =
                          listOf(
                              DigitalClockConfig.FONT_LIGHT to "Light",
                              DigitalClockConfig.FONT_NORMAL to "Normal",
                              DigitalClockConfig.FONT_BOLD to "Bold",
                              DigitalClockConfig.FONT_MONO to "Mono",
                              DigitalClockConfig.FONT_SERIF to "Serif",
                              DigitalClockConfig.FONT_SEGMENT_LED to "LED",
                              DigitalClockConfig.FONT_DIGITAL_7 to "Digital",
                              DigitalClockConfig.FONT_TECHNOLOGY to "Tech"),
                      coerce = oneOf(
                          DigitalClockConfig.FONT_LIGHT, DigitalClockConfig.FONT_NORMAL,
                          DigitalClockConfig.FONT_BOLD, DigitalClockConfig.FONT_MONO,
                          DigitalClockConfig.FONT_SERIF, DigitalClockConfig.FONT_SEGMENT_LED,
                          DigitalClockConfig.FONT_DIGITAL_7, DigitalClockConfig.FONT_TECHNOLOGY),
                      visible = { _, _ -> false },
                      scope = SettingScope.HOUSEHOLD), // folded into the face preset on-device
                  EnumSpec(
                      "size",
                      "Size",
                      get = { it.size },
                      set = DigitalClockConfig::setSize,
                      options =
                          listOf(
                              DigitalClockConfig.SIZE_SMALL to "Small",
                              DigitalClockConfig.SIZE_MEDIUM to "Medium",
                              DigitalClockConfig.SIZE_LARGE to "Large",
                              DigitalClockConfig.SIZE_XL to "XL"),
                      coerce = oneOf(
                          DigitalClockConfig.SIZE_SMALL, DigitalClockConfig.SIZE_MEDIUM,
                          DigitalClockConfig.SIZE_LARGE, DigitalClockConfig.SIZE_XL),
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD),
                  EnumSpec(
                      "layout",
                      "Position",
                      get = { it.layout },
                      set = DigitalClockConfig::setLayout,
                      options =
                          listOf(
                              DigitalClockConfig.LAYOUT_CENTER to "Center",
                              DigitalClockConfig.LAYOUT_TOP to "Top",
                              DigitalClockConfig.LAYOUT_BOTTOM to "Bottom",
                              DigitalClockConfig.LAYOUT_MINIMAL to "Minimal"),
                      coerce = oneOf(
                          DigitalClockConfig.LAYOUT_CENTER, DigitalClockConfig.LAYOUT_TOP,
                          DigitalClockConfig.LAYOUT_BOTTOM, DigitalClockConfig.LAYOUT_MINIMAL),
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD),
                  EnumSpec(
                      "background",
                      "Background",
                      get = { it.background },
                      set = DigitalClockConfig::setBackground,
                      options =
                          listOf(
                              DigitalClockConfig.BG_BLACK to "Black",
                              DigitalClockConfig.BG_GRADIENT to "Gradient",
                              DigitalClockConfig.BG_RED to "Red"),
                      coerce = oneOf(
                          DigitalClockConfig.BG_BLACK, DigitalClockConfig.BG_GRADIENT,
                          DigitalClockConfig.BG_RED),
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD),
                  EnumSpec(
                      "glow",
                      "Glow",
                      get = { it.glow },
                      set = DigitalClockConfig::setGlow,
                      options =
                          listOf(
                              DigitalClockConfig.GLOW_NONE to "None",
                              DigitalClockConfig.GLOW_SOFT to "Soft",
                              DigitalClockConfig.GLOW_STRONG to "Strong"),
                      coerce = oneOf(
                          DigitalClockConfig.GLOW_NONE, DigitalClockConfig.GLOW_SOFT,
                          DigitalClockConfig.GLOW_STRONG),
                      visible = { _, _ -> false },
                      scope = SettingScope.HOUSEHOLD), // folded into the face preset on-device
                  BoolSpec(
                      "showDate",
                      "Show date",
                      get = { it.showDate },
                      set = DigitalClockConfig::setShowDate,
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "showSeconds",
                      "Show seconds",
                      get = { it.showSeconds },
                      set = DigitalClockConfig::setShowSeconds,
                      visible = { _, s -> s.enabled },
                      scope = SettingScope.HOUSEHOLD),
              ),
          sections =
              mapOf(
                  "face" to "Clock face",
                  "style" to "Clock style",
                  "color" to "Appearance",
                  "font" to "Appearance",
                  "size" to "Appearance",
                  "layout" to "Layout & background",
                  "background" to "Layout & background",
                  "glow" to "Layout & background",
                  "showDate" to "Extras",
                  "showSeconds" to "Extras"),
          defaults = { DigitalClockConfig.Settings() },
          onApplied = { c, keys ->
            if ("enabled" in keys) SettingsGuard.reaffirmScreensaver(c)
          },
      )

  /**
   * The welcome-back overlay ([WelcomeConfig]) shown when the screensaver starts. The registry
   * models the scalar toggles and the display duration; the Float fields (opacity, text sizes,
   * letter spacing) and the ARGB color ints and the free-text greetings / voice picker stay in the
   * bespoke [WelcomeSettingsActivity] — the registry has no [FloatSpec], and color pickers / text
   * editors / TTS voice enumeration are bespoke UI it can't render. Those fields are listed in the
   * tripwire's `managedElsewhere`.
   */
  val welcome: SettingsDomain<WelcomeConfig.Settings> =
      SettingsDomain(
          id = "welcome",
          title = "Welcome",
          load = WelcomeConfig::load,
          specs =
              listOf(
                  IntSpec(
                      "durationMs",
                      "Display duration",
                      get = { it.durationMs },
                      set = WelcomeConfig::setDuration,
                      min = 1000,
                      max = 10000,
                      step = 200,
                      format = { "${it / 1000.0}s" },
                      help = "How long the welcome overlay shows before auto-dismissing.",
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "showGreeting",
                      "Show greeting",
                      get = { it.showGreeting },
                      set = WelcomeConfig::setShowGreeting,
                      help = "Show a time-of-day greeting (\"Good morning\").",
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "showClock",
                      "Show clock",
                      get = { it.showClock },
                      set = WelcomeConfig::setShowClock,
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "showDate",
                      "Show date",
                      get = { it.showDate },
                      set = WelcomeConfig::setShowDate,
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "enableTts",
                      "Speak greeting",
                      get = { it.enableTts },
                      set = WelcomeConfig::setEnableTts,
                      help = "Speak the greeting through Android TTS when the overlay shows.",
                      scope = SettingScope.HOUSEHOLD),
              ),
          defaults = { WelcomeConfig.Settings() },
      )

  val homeDashboard: SettingsDomain<HomeDashboardConfig.Settings> =
      SettingsDomain(
          id = "home_dashboard",
          title = "Home dashboard",
          load = HomeDashboardConfig::load,
          specs =
              listOf(
                  StringSpec(
                      key = "url",
                      title = "Dashboard address",
                      get = { it.url },
                      set = HomeDashboardConfig::setUrl,
                      applyWhen = { HomeDashboardConfig.normalizeUrl(it) != null },
                      help = "An HTTP or HTTPS dashboard address. Leave blank to disable.",
                      scope = SettingScope.HOUSEHOLD,
                  ),
              ),
          defaults = { HomeDashboardConfig.Settings() },
          onApplied = { _, _ -> invalidateApprovedDashboardInventory() },
      )

  val calendarPacks: SettingsDomain<CalendarPacks.Settings> = SettingsDomain(
      id = "calendarpacks",
      title = "Almanac",
      load = CalendarPacks::load,
      specs = CalendarPacks.AVAILABLE.map { pack ->
        BoolSpec(
            key = pack.id, title = pack.title,
            get = { settings: CalendarPacks.Settings -> settings.isEnabled(pack.id) },
            set = { context, enabled -> CalendarPacks.setEnabled(context, pack.id, enabled) },
            help = pack.blurb,
            scope = SettingScope.HOUSEHOLD,
        )
      },
      defaults = { CalendarPacks.Settings() },
  )

  val all: List<SettingsDomain<*>> =
      listOf(screensaver, calendar, immortal, mqtt, quickbar, fleet, chime, digitalclock, welcome, sunrise,
          homeDashboard, calendarPacks, DinnerSettings.domain,
          com.immortal.launcher.ShareSettings.domain, HouseholdListSettings.domain, GuestSettings.domain,
          MusicSettings.domain, FollowMeSettings.domain, BriefingSettings.domain, DoorbellSettings.domain,
          ControlCenterSettings.domain, CallingSettings.domain, JarvisSettings.domain, AnnounceSettings.domain,
          UpdateSettings.domain, AlarmSkipSettings.domain,
          NoteOnHomeSettings.domain,
          WeatherFullSettings.domain,
          NewsSourceSettings.domain,
          CalendarWeekSettings.domain,
          TomorrowCardSettings.domain,
          ReminderLaterSettings.domain,
          TimerFavouritesSettings.domain,
          BriefingDueSettings.domain)

  /**
   * Domains that exist only so household sync can carry settings edited on their own picker
   * screens. Not rendered and not on the phone remote; scope rules apply exactly as in [all].
   */
  val syncOnly: List<SettingsDomain<*>> = listOf(PhotoFrameSyncSettings.domain, WeatherSettings.domain)
}
