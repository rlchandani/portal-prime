/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.settings

import com.immortal.launcher.ScreensaverConfig

/** Said wherever the switch is shown, in full: it is the only place the household learns what is sent. */
internal const val PHOTO_PLACE_HELP =
    "Names the place under your own photos. To find the name, the photo's rough location (about 1 km) is sent to " +
        "BigDataCloud, an online service. Off sends nothing."

/** Presentation policy shared by the native renderer and phone schema. Never mutates settings. */
object SettingsPresentation {
  private val advancedControls = setOf(
      "calendarpacks.romanian", "calendarpacks.irish", "calendarpacks.prayer",
      "immortal.hideStatusBar", "immortal.stayInStartupApp", "sources.albumRefresh", "screensaver.cacheEnabled",
      "screensaver.batterySaver", "screensaver.presenceMode", "screensaver.idleSleepMin",
      "screensaver.closeAppOnSleep", "screensaver.ambientDashboard", "screensaver.gestureWave",
      "dismiss.haPath", "welcome.durationMs", "welcome.voice", "welcome.greetingNight",
      "welcome.greetingMorning", "welcome.greetingAfternoon", "welcome.greetingEvening", "welcome.opacity",
      "immich.url", "immich.key", "immich.album", "smb.host", "smb.share", "smb.path",
      "smb.username", "smb.password", "dav.url", "dav.username", "dav.password", "web.url",
      "immortal.multiRoomEnabled", "immortal.snapcastHost", "immortal.maPort",
      "immortal.maUsername", "immortal.maPassword", "immortal.maApiToken", "immortal.maPlayerId",
      "mqtt.enabled", "mqtt.host", "mqtt.port",
      "mqtt.username", "mqtt.password", "mqtt.useTls", "alpaca.key", "alpaca.secret",
      "options.type", "options.deltaMin", "options.deltaMax", "options.expiry", "options.symbol",
      "screensaver.albumRefreshMin", "screensaver.cacheBudgetGb", "screensaver.antiBurnIn",
      "screensaver.darkRoomLux",
      "mqtt.validateCert", "digitalclock.style", "digitalclock.color", "digitalclock.font",
      "digitalclock.glow", "ha.url", "ha.token")
  private val shortHelp = mapOf(
      "immortal.stayInStartupApp" to "Keep the last app that launches after reboot. Off returns to Hearthpane.",
      "immortal.weatherRainChance" to "Today's chance, beside the high and low on Home's Weather card.",
      "immortal.maApiToken" to "API token preferred. Blank keeps the saved token; provider credentials stay on the server.",
      "immortal.maPlayerId" to "Raw Music Assistant player_id, up to 256 printable characters; blank leaves selection unset.",
      "calendarpacks.romanian" to "Today’s name-days and Orthodox feasts.",
      "calendarpacks.irish" to "Bank holidays and saints’ days in Ireland.",
      "calendarpacks.prayer" to "Daily Islamic prayer times using the weather location.",
      "calendar.url" to "Home shows today and the next two days.",
      "calendar.widgetOn" to "Does not hide the calendar widget on Home.",
      "screensaver.enabled" to "Show photos when your Portal is idle.",
      "screensaver.mode" to "Choose how your photos appear.",
      "screensaver.intervalSec" to "Seconds between photos, from 5 to 600.",
      "screensaver.photo_motion" to "Let photos move gently between transitions.",
      "screensaver.keep_people_in_frame" to "Keep detected faces visible as photos move.",
      "screensaver.photoPlace" to PHOTO_PLACE_HELP,
      "screensaver.swipePhotos" to "The photo follows your finger. A light brush changes nothing.",
      "screensaver.photoDate" to "The day a photo was taken, when the photo itself says so.",
      "screensaver.largeWeather" to "In large type with today's high and low, on the ${com.immortal.launcher.Brand.NAME} clock face.",
      "screensaver.clockFace" to "Choose how the time appears.",
      "screensaver.photoSource" to "Choose the photos on your screen.",
      "screensaver.dismissTarget" to "Choose what opens when you leave the screensaver.",
      "screensaver.overnightEnabled" to "Let the screen rest overnight.",
      "screensaver.darkRoomClock" to "Show a dim clock when the room is dark. Requires a light sensor.",
      "screensaver.darkRoomLux" to "Dark for 20 seconds enters the clock; brighter light restores photos.",
      "screensaver.nightClockBrightness" to "Dim only the night clock; daytime brightness stays unchanged.",
      "screensaver.nightClockTone" to "Choose a gentle warm or red clock.",
      "screensaver.sleepTimerEnabled" to "Turn the screen off after a set time.",
      "screensaver.pauseAudioOnSleep" to "Pause playback when the screen goes to sleep.",
      "display.auto" to "Adjust brightness to the room.",
      "display.nightShift" to "Use warmer colors after dark.",
      "welcome.enableTts" to "Read the greeting aloud.",
      "welcome.userName" to "Personalize your greeting.",
      "chime.quietHoursOn" to "Silence scheduled sounds. Matching times silence nothing.",
      // Subtitles the approved split-view mock shows (accurate to what each switch does).
      "chime.hourlyChimeOn" to "A soft chime on the hour.",
      "chime.spokenTimeOn" to "Says the time after the chime.",
      "chime.goldenHourOn" to "A gentle sound at sunrise and sunset.",
      // Shown without Advanced too: these say what leaves the Portal.
      "jarvis.learnFromConversations" to "Also turns on Closer reading, below, unless you switch that off.",
      "jarvis.closerReading" to "Sends your own words, as text, to a cloud AI model after each chat.",
      "quickbar.enabled" to "A floating button to jump between apps.")
  /** Rows whose own help is said without Advanced too: who can reach this room, what stays silent, what must stay on. */
  private val alwaysExplained = setOf(
      "calling.whoCanCall", "calling.ringVolume", "calling.quietMode", "calling.dropInsOn", "calling.messagesOn",
      "calling.phonesOn",
      "doorbell.chime", "doorbell.cooldownSec", "doorbell.listen",
      "controlcenter.portalMode", "controlcenter.bannersListen", "controlcenter.sharedRoom",
      "controlcenter.bannersInfo", "controlcenter.criticalSoundAtNight", "controlcenter.askUnlock",
      "controlcenter.askGarage", "controlcenter.mapPeople",
      "updates.waitDays", "alarmskip.enabled",
      "noteonhome.enabled",
      "weatherfull.enabled",
      "newssource.enabled",
      "calendarweek.enabled",
      "tomorrowcard.enabled",
      "reminderlater.enabled",
      "timerfavourites.enabled",
      "briefingdue.enabled")

  fun isAdvanced(domainId: String, key: String): Boolean = "$domainId.$key" in advancedControls
  fun isAdvancedOption(domainId: String, key: String, value: String): Boolean =
      domainId == "screensaver" && key == "mode" && !ScreensaverConfig.isNativeStage(value)

  /** Preserve a saved legacy selection even when its other choices are hidden. */
  fun visibleEnumOptions(
      domainId: String, key: String, options: List<Pair<String, String>>,
      selected: String, advanced: Boolean,
  ): List<Pair<String, String>> = options.filter { (value, _) ->
    advanced || value == selected || !isAdvancedOption(domainId, key, value)
  }

  /** The help shown without Advanced: the short text, or [fullHelp] for the few rows that need all of it. */
  fun conciseHelp(domainId: String, key: String, fullHelp: String?): String {
    val id = "$domainId.$key"
    return shortHelp[id] ?: fullHelp.orEmpty().takeIf { id in alwaysExplained }.orEmpty()
  }
}
