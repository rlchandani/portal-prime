/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Every word of the room picture. Pure. */
internal object RoomLookCopy {
  const val SECTION = "Home Assistant pictures"
  const val SWITCH = "Let Home Assistant ask for a picture"
  const val HELP = "Off unless someone turns it on here. One picture at a time, never sound. Everyone in the room sees a " +
      "countdown and can say no."
  const val NOT_CONNECTED = "Home Assistant isn’t connected for pictures yet, so this stays off. You can still try a picture here."
  const val HOLD_TITLE = "Let Home Assistant ask for a picture?"
  const val HOLD_HELP = "Someone at this Portal must turn this on. Never from a phone, the phone remote or another Portal."
  const val TRY = "Try a picture here"
  const val TRY_HELP = "Countdown, camera and picture on this Portal only. Nothing is sent, and it is deleted when you close it."

  const val HA_TITLE = "Home Assistant wants a picture of this room."
  const val TRY_TITLE = "A test picture of this room. It is not sent."
  const val NOT_NOW = "Not now"
  const val TAKING = "Taking picture"
  const val CAMERA_ON = "Camera on · one picture, no sound"
  const val PICTURE = "This is the picture. It was not sent."
  const val DELETE = "Delete and close"
  const val CLOSE = "Close"
  const val COVERED_OR_DARK = "Camera covered or too dark"
  const val NO_PICTURE = "The camera couldn’t take a picture. Nothing was sent."

  fun time(time: RoomLookTime): String = when (time) {
    RoomLookTime.ONE_HOUR -> "For 1 hour"
    RoomLookTime.FOUR_HOURS -> "For 4 hours"
    RoomLookTime.UNTIL_QUIET -> "Until quiet hours (12 hours at most)"
  }

  fun allowedUntil(untilMs: Long, zone: ZoneId, use24: Boolean, locale: Locale = Locale.getDefault()): String =
      "Pictures allowed until " +
          DateTimeFormatter.ofPattern(if (use24) "H:mm" else "h:mm a", locale).format(Instant.ofEpochMilli(untilMs).atZone(zone))

  /** What a screen reader says at [step], in one place that stays, so each change is spoken. */
  fun spoken(title: String, step: RoomLookStep?): String = when (step) {
    null -> title
    is RoomLookStep.Countdown -> if (step.seconds == COUNT_FROM) "$title ${step.seconds}" else "${step.seconds}"
    RoomLookStep.Taking, RoomLookStep.Keeping -> TAKING
    RoomLookStep.Picture -> PICTURE
    is RoomLookStep.Ended -> end(step.end).orEmpty()
  }

  private const val COUNT_FROM = 5

  /** The last line on the screen; null when it closes without one. */
  fun end(end: RoomLookEnd): String? = when (end) {
    RoomLookEnd.NotNow, RoomLookEnd.Closed -> null
    RoomLookEnd.CoveredOrDark -> COVERED_OR_DARK
    RoomLookEnd.NoPicture -> NO_PICTURE
    is RoomLookEnd.Refused -> refusal(end.why)
  }

  /** Why not, for the person at the Portal. Home Assistant is never told. */
  fun refusal(why: RoomLookRefusal): String = when (why) {
    RoomLookRefusal.NEEDS_PERSON -> "Touch this Portal’s own screen to do this. It has to wait until 2 minutes after the phone " +
        "remote was used or Hearthpane started."
    RoomLookRefusal.NO_CAMERA_PERMISSION -> "Hearthpane needs the camera permission for a picture."
    RoomLookRefusal.QUIET_HOURS -> "No pictures in quiet hours (Sounds › Chimes)."
    RoomLookRefusal.SCREEN_DIM -> "The screen is too dim. Make it brighter so everyone can see the countdown."
    RoomLookRefusal.IN_CALL -> "Not during a call."
    RoomLookRefusal.JARVIS -> "The microphone is in use. Try again in a moment."
    RoomLookRefusal.ALARM -> "Not while an alarm or alert is on."
    RoomLookRefusal.KIDS_MODE -> "Not in kids mode."
    RoomLookRefusal.GUEST_MODE -> "Not in guest mode."
    RoomLookRefusal.RECOGNITION_PAUSED -> "Not while recognition is paused."
    RoomLookRefusal.NOT_PAIRED, RoomLookRefusal.HA_CHANGED -> NOT_CONNECTED
    else -> "No picture right now. Nothing was sent."
  }
}
