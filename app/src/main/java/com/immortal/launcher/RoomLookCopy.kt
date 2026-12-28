/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Every word of the room picture. Pure. */
internal object RoomLookCopy {
  const val SECTION = "Home Assistant pictures"
  const val SWITCH = "Let Home Assistant ask for a picture"
  /** Two things look like "the photos": Hearthpane's own frame screen, where it works, and the system screensaver, which has to make way for it. */
  const val WHERE = "It works while Home is showing with nothing open, and over the photos. When the Portal’s own screensaver shows " +
      "them, Hearthpane’s photos come first, which takes a few seconds. Overnight, or when the Portal " +
      "reports nobody there, a press then does nothing."
  const val HELP = "Off unless someone turns it on here. One picture at a time, never sound. Everyone in the room sees a " +
      "countdown and can say no. " + WHERE
  const val NOT_CONNECTED = "Home Assistant isn’t connected for pictures yet, so this stays off. You can still try a picture here."
  const val CONNECTED = "Home Assistant is connected and can’t ask for a picture until someone here allows it."
  const val CHANGED = "Home Assistant’s address or token changed. Connect it for pictures again."
  const val LOST = "What this Portal keeps about Home Assistant can’t be read. Try again later, or forget it and connect again."
  const val HOLD_TITLE = "Let Home Assistant ask for a picture?"
  const val HOLD_HELP = "Someone at this Portal must turn this on. Never from a phone, the phone remote or another Portal."
  const val TRY = "Try a picture here"
  const val TRY_HELP = "Countdown, camera and picture on this Portal only. Nothing is sent, and it is deleted when you close it."

  const val CONNECT = "Connect Home Assistant for pictures"
  const val CONNECT_HELP = "Choose the button, who may press it, and where the picture goes. That person needs " +
      "their own Home Assistant user, not the one the Portals sign in with. This doesn’t allow any picture yet. " + WHERE
  const val FINDING = "Asking Home Assistant…"
  const val PICK_BUTTON = "Which button asks for a picture?"
  const val PICK_BUTTON_HELP = "Best is a button helper made only for this: in Home Assistant, Settings › Devices & services › " +
      "Helpers › Button."
  const val NO_BUTTONS = "Home Assistant has no button yet. Make a button helper there, then come back."
  const val OTHER_BUTTONS = "Show the buttons of devices too"
  const val PICK_PERSON = "Who may press it?"
  const val PICK_PERSON_HELP = "Only this person’s own press counts. Automations and everyone else are ignored."
  const val NO_PEOPLE = "Nobody can be chosen. In Home Assistant, add a person with their own user, not the one the Portals " +
      "sign in with, then come back."
  const val TOKEN_USER = "Not listed: the person whose Home Assistant user the Portals sign in with. A Portal could press the button " +
      "in their name. To ask for pictures, they need a second user."
  const val CAMERA = "Add the camera to Home Assistant"
  const val CAMERA_HELP = "Put these lines in configuration.yaml, which may have only one “camera:” block, and restart Home Assistant. Scan the code to get them on your " +
      "phone. They are secret and shown only now."
  const val CAMERA_QR = "Code with the camera lines for Home Assistant"
  const val HOLD_CONNECT = "Hold for 2 seconds to connect"
  const val FORGET = "Forget Home Assistant for pictures"
  const val FORGET_HELP = "Turns pictures off and erases the button, the person and the secret address on this Portal."
  const val FORGET_TITLE = "Forget Home Assistant for pictures?"
  const val FORGET_NOW = "Forget"
  const val FORGETTING = "Forgetting…"

  const val HA_TITLE = "Home Assistant wants a picture of this room."
  const val TRY_TITLE = "A test picture of this room. It is not sent."
  const val NOT_NOW = "Not now"
  const val TAKING = "Taking picture"
  const val SENDING = "Sending the picture to Home Assistant"
  const val NOT_SENT = "The picture was not sent."
  const val MAYBE_SENT = "Home Assistant didn’t confirm the picture. It may have arrived."
  const val CAMERA_ON = "Camera on · one picture, no sound"
  const val PICTURE = "This is the picture. It was not sent."
  const val DELETE = "Delete and close"
  const val CLOSE = "Close"
  const val COVERED_OR_DARK = "Camera covered or too dark"
  const val NO_PICTURE = "The camera couldn’t take a picture. Nothing was sent."

  const val CAMERA_ADD = "I already have a “camera:” block"
  const val CAMERA_NEW = "I have no “camera:” block yet"
  const val CAMERA_ADD_HELP = "Add these lines at the end of that block, as far in as the entries that are there."

  /**
   * What goes into Home Assistant's configuration.yaml for its push camera. [added]: the entry alone, for a `camera:` block
   * that is there already, such as another Portal's; a second block would replace the first.
   */
  fun cameraLines(target: RoomLookTarget, portal: String, added: Boolean): String {
    val entry = "  - platform: push\n    name: \"${cameraName(target, portal)}\"\n    webhook_id: ${target.webhookId}"
    return if (added) entry else "camera:\n$entry"
  }

  /** Its own for every pairing, also when two Portals have the same name. The mark is a hash, so it tells nothing about the id. */
  private fun cameraName(target: RoomLookTarget, portal: String): String {
    val plain = portal.filter { it.isLetterOrDigit() || it in " -_.’'" }.trim().take(MAX_NAME)
    val hash = MessageDigest.getInstance("SHA-256").digest(target.webhookId.toByteArray(Charsets.UTF_8))
    val mark = RoomLookTarget.hex(hash).take(MARK_CHARS)
    return listOf("Portal picture", plain, mark).filter { it.isNotEmpty() }.joinToString(" ")
  }

  private const val MAX_NAME = 40
  private const val MARK_CHARS = 4

  fun problem(why: RoomLookProblem): String = when (why) {
    RoomLookProblem.NOT_CONNECTED -> "Connect Home Assistant to this Portal first (Settings › Home Assistant)."
    RoomLookProblem.NO_HTTPS -> "This Portal reaches Home Assistant over http://, which isn’t encrypted. Pictures need an " +
        "https:// address with a certificate this Portal trusts."
    RoomLookProblem.BAD_ADDRESS -> "The saved Home Assistant address can’t be used. Pictures need a plain https:// address."
    RoomLookProblem.CERTIFICATE -> "This Portal doesn’t trust Home Assistant’s certificate for that address, so nothing was sent."
    RoomLookProblem.UNREACHABLE -> "Home Assistant didn’t answer. Try again in a moment."
    RoomLookProblem.TOKEN_REFUSED -> "Home Assistant refused this Portal’s token."
    RoomLookProblem.BAD_ANSWER -> "Home Assistant gave an answer this Portal doesn’t understand."
  }

  /** What Settings says while nothing is allowed. */
  fun standing(setup: RoomLookSetup): String = when {
    !setup.readable -> LOST
    setup.changed -> CHANGED
    !setup.paired -> NOT_CONNECTED
    else -> CONNECTED
  }

  /** Why the pairing wasn't kept. */
  fun notPaired(why: RoomLookRefusal): String = when (why) {
    RoomLookRefusal.NEEDS_PERSON, RoomLookRefusal.HA_CHANGED -> refusal(why)
    RoomLookRefusal.UNREADABLE -> LOST
    else -> "That couldn’t be saved. Try again."
  }

  fun forgotten(result: RoomLookForgotten): String = when (result) {
    RoomLookForgotten.DONE -> "Forgotten. You can also remove the camera and the button in Home Assistant."
    RoomLookForgotten.CARD_FAILED -> "Forgotten here. Home Assistant may still show the last picture: remove its camera there."
    RoomLookForgotten.NOT_ERASED -> "Pictures are off, but this couldn’t be erased. Try again."
    RoomLookForgotten.ALREADY_FORGETTING -> FORGETTING
  }

  fun time(time: RoomLookTime): String = when (time) {
    RoomLookTime.ONE_HOUR -> "For 1 hour"
    RoomLookTime.FOUR_HOURS -> "For 4 hours"
    RoomLookTime.UNTIL_QUIET -> "Until quiet hours (12 hours at most)"
  }

  fun allowedUntil(untilMs: Long, zone: ZoneId, use24: Boolean, locale: Locale = Locale.getDefault()): String =
      "Pictures allowed until " + clock(untilMs, zone, use24, locale)

  fun clock(ms: Long, zone: ZoneId, use24: Boolean, locale: Locale = Locale.getDefault()): String =
      DateTimeFormatter.ofPattern(if (use24) "H:mm" else "h:mm a", locale).format(Instant.ofEpochMilli(ms).atZone(zone))

  /** What a screen reader says at [step], in one place that stays, so each change is spoken. */
  fun spoken(title: String, step: RoomLookStep?): String = when (step) {
    null -> title
    is RoomLookStep.Countdown -> if (step.seconds == COUNT_FROM) "$title ${step.seconds}" else "${step.seconds}"
    RoomLookStep.Taking, RoomLookStep.Keeping -> TAKING
    RoomLookStep.Picture -> PICTURE
    RoomLookStep.Sending -> SENDING
    is RoomLookStep.Ended -> end(step.end).orEmpty()
  }

  private const val COUNT_FROM = 5

  /** The last line on the screen; null when it closes without one. */
  fun end(end: RoomLookEnd): String? = when (end) {
    RoomLookEnd.NotNow, RoomLookEnd.Closed -> null
    RoomLookEnd.CoveredOrDark -> COVERED_OR_DARK
    RoomLookEnd.NoPicture -> NO_PICTURE
    is RoomLookEnd.Sent -> "Sent to Home Assistant ${end.at}"
    RoomLookEnd.NotSent -> NOT_SENT
    RoomLookEnd.MaybeSent -> MAYBE_SENT
    is RoomLookEnd.Refused -> refusal(end.why)
  }

  /** Why not, for the person at the Portal. Home Assistant is never told. */
  fun refusal(why: RoomLookRefusal): String = when (why) {
    RoomLookRefusal.NEEDS_PERSON -> "Touch this Portal’s own screen to do this. It has to wait until 2 minutes after the phone " +
        "remote was used or Hearthpane started."
    RoomLookRefusal.NO_CAMERA_PERMISSION -> "Hearthpane needs the camera permission. “Try a picture here” asks for it."
    RoomLookRefusal.QUIET_HOURS -> "No pictures in quiet hours (Sounds › Chimes)."
    RoomLookRefusal.SCREEN_DIM -> "The screen is too dim. Make it brighter so everyone can see the countdown."
    RoomLookRefusal.IN_CALL -> "Not during a call."
    RoomLookRefusal.JARVIS -> "The microphone is in use. Try again in a moment."
    RoomLookRefusal.ALARM -> "Not while an alarm or alert is on."
    RoomLookRefusal.KIDS_MODE -> "Not in kids mode."
    RoomLookRefusal.GUEST_MODE -> "Not in guest mode."
    RoomLookRefusal.RECOGNITION_PAUSED -> "Not while recognition is paused."
    RoomLookRefusal.NOT_PAIRED -> NOT_CONNECTED
    RoomLookRefusal.HA_CHANGED -> CHANGED
    else -> "No picture right now. Nothing was sent."
  }
}
