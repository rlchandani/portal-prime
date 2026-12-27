/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.ZoneId

/**
 * Why no picture is taken. [code] is all a log line may say, and Home Assistant is told nothing: the reason could
 * reveal who is home.
 */
internal enum class RoomLookRefusal(val code: String) {
  NOT_PAIRED("not_paired"),
  NEEDS_PERSON("needs_person"),
  NOT_ALLOWED("not_allowed"),
  TIME_UP("time_up"),
  RESTARTED("restarted"),
  QUIET_HOURS("quiet_hours"),
  HA_CHANGED("ha_changed"),
  NO_CAMERA_PERMISSION("no_camera_permission"),
  NOT_IN_FRONT("not_in_front"),
  SCREEN_NOT_AWAKE("screen_not_awake"),
  SCREEN_DIM("screen_dim"),
  IN_CALL("in_call"),
  JARVIS("jarvis"),
  ALARM("alarm"),
  KIDS_MODE("kids_mode"),
  GUEST_MODE("guest_mode"),
  RECOGNITION_PAUSED("recognition_paused"),
  ALREADY_RUNNING("already_running"),
  ONE_A_MINUTE("one_a_minute"),
  SIX_AN_HOUR("six_an_hour"),
  TWENTY_A_DAY("twenty_a_day"),
  NOT_STORED("not_stored"),
  /** What is stored can't be read right now. It says nothing about the permission, so it doesn't end one. */
  UNREADABLE("unreadable"),
  /** This request is over. */
  NOT_RUNNING("not_running"),
  /** The permission or the pairing this request started under was replaced. */
  REPLACED("replaced"),
  FORGETTING("forgetting"),
}

/**
 * The Portal as it is right now. Null means "couldn't be read", which refuses exactly as the unsafe answer would.
 * [haMark] is [RoomLookPairing.mark] of the saved Home Assistant connection, null when there is none.
 */
internal data class RoomLookFacts(
    val cameraGranted: Boolean?,
    val inFront: Boolean?,
    val screenAwake: Boolean?,
    val screenBright: Boolean?,
    /** Any call: Hearthpane's (ringing included), Meta's or another app's. */
    val inCall: Boolean?,
    val jarvisTalking: Boolean?,
    /** A ringing alarm, the sunrise light or a critical alert has the screen ([ScreenOwner.interrupting]). */
    val alarm: Boolean?,
    val kidsMode: Boolean?,
    val guestMode: Boolean?,
    /** "Don't recognise me" is running for the household. */
    val recognitionPaused: Boolean?,
    val quiet: RoomLookQuiet?,
    val haMark: String?,
    val zone: ZoneId,
)

/** Someone standing at the Portal, for turning this on ([CallInPerson] explains the phone remote's injected taps). */
internal data class RoomLookPerson(
    /** The confirm button was held for [CallInPerson.HOLD_MS]. */
    val held: Boolean,
    /** [CallInPerson.confirmed]. */
    val remoteQuiet: Boolean,
    /** How long this process has run: the record of remote input is in memory, so a fresh start knows nothing. */
    val appUpMs: Long,
) {
  /** The touch came from this Portal's own screen. Enough for a test picture, which leaves nothing on and goes nowhere. */
  val here: Boolean get() = remoteQuiet && appUpMs >= CallInPerson.REMOTE_QUIET_MS
  val present: Boolean get() = held && here
}

/** Whether a picture may be taken. Pure, so every refusal is tested on the JVM; [RoomLookGate] holds the state. */
internal object RoomLookPolicy {
  /** The refusals that end the permission for good instead of only this request. */
  val ENDS_PERMISSION: Set<RoomLookRefusal> = setOf(RoomLookRefusal.NOT_PAIRED, RoomLookRefusal.TIME_UP,
      RoomLookRefusal.RESTARTED, RoomLookRefusal.QUIET_HOURS, RoomLookRefusal.HA_CHANGED)

  /** Everything but the limits: asked at the request, during the countdown and right before the picture leaves. */
  fun refusal(pairing: RoomLookPairing?, grant: RoomLookGrant?, now: RoomLookMoment, facts: RoomLookFacts): RoomLookRefusal? =
      permission(pairing, grant, now, facts) ?: screen(facts) ?: people(facts)

  /**
   * The same for "Try a picture here", whose picture stays on this Portal: every check on the room and the screen, but
   * no pairing, permission or limit.
   */
  fun testRefusal(now: RoomLookMoment, facts: RoomLookFacts): RoomLookRefusal? {
    val quiet = facts.quiet ?: return RoomLookRefusal.QUIET_HOURS
    if (RoomLookWindow.quietAt(now.wallMs, quiet, facts.zone)) return RoomLookRefusal.QUIET_HOURS
    return screen(facts) ?: people(facts)
  }

  private fun permission(pairing: RoomLookPairing?, grant: RoomLookGrant?, now: RoomLookMoment,
                         facts: RoomLookFacts): RoomLookRefusal? = when {
    pairing == null -> RoomLookRefusal.NOT_PAIRED
    pairing.haMark != facts.haMark -> RoomLookRefusal.HA_CHANGED
    grant == null -> RoomLookRefusal.NOT_ALLOWED
    else -> RoomLookWindow.over(grant, now, facts.quiet, facts.zone)
  }

  private fun screen(f: RoomLookFacts): RoomLookRefusal? = when {
    f.cameraGranted != true -> RoomLookRefusal.NO_CAMERA_PERMISSION
    f.inFront != true -> RoomLookRefusal.NOT_IN_FRONT
    f.screenAwake != true -> RoomLookRefusal.SCREEN_NOT_AWAKE
    f.screenBright != true -> RoomLookRefusal.SCREEN_DIM
    else -> null
  }

  private fun people(f: RoomLookFacts): RoomLookRefusal? = when {
    f.inCall != false -> RoomLookRefusal.IN_CALL
    f.jarvisTalking != false -> RoomLookRefusal.JARVIS
    f.alarm != false -> RoomLookRefusal.ALARM
    f.kidsMode != false -> RoomLookRefusal.KIDS_MODE
    f.guestMode != false -> RoomLookRefusal.GUEST_MODE
    f.recognitionPaused != false -> RoomLookRefusal.RECOGNITION_PAUSED
    else -> null
  }
}
