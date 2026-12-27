/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.text.format.DateFormat
import android.view.WindowManager
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * This Portal's one [RoomLookGate], for the settings page and the "Pictures allowed until" line. Nothing can turn it on
 * yet, because no Home Assistant can be paired. The calls that read the store or the facts belong on a worker thread.
 */
internal object RoomLookPortal {
  @Volatile private var gate: RoomLookGate? = null
  private val allowedState = MutableStateFlow(false)
  /** May pictures be asked for? So Home and the photo frame do nothing at all while this is off. */
  val allowed: StateFlow<Boolean> = allowedState.asStateFlow()

  private fun gate(context: Context): RoomLookGate = gate ?: synchronized(this) {
    gate ?: RoomLookGate(RoomLookStore.repository(context)) { allowedState.value = false }.also { gate = it }
  }

  fun paired(context: Context): Boolean = RoomLookStore.repository(context).state.pairing != null

  /** Who is touching the screen right now ([RoomLookPerson]). Ask at the touch, not later. */
  fun person(held: Boolean): RoomLookPerson = RoomLookPerson(held, CallInPerson.confirmed(System.currentTimeMillis()),
      SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime())

  /** Null when pictures are allowed now. */
  fun allow(context: Context, time: RoomLookTime, person: RoomLookPerson): RoomLookRefusal? {
    val why = gate(context).allow(time, RoomLookStore.now(context), person, fromSettings(context))
    if (why == null) allowedState.value = true
    return why
  }

  /** Off. Anyone may, from anywhere on the page. */
  fun stop() { gate?.stop() }

  /** "Pictures allowed until 6:00 PM", or null when they aren't. */
  fun line(context: Context): String? {
    if (!allowedState.value) return null
    val quiet = runCatching { RoomLookAndroidSource.quiet(context) }.getOrNull()
    val zone = ZoneId.systemDefault()
    val until = gate?.allowedUntil(RoomLookStore.now(context), quiet, zone)
    if (until == null) allowedState.value = false
    return until?.let { RoomLookCopy.allowedUntil(it, zone, DateFormat.is24HourFormat(context)) }
  }

  /** "Try a picture here". Null when the screen may be started now: it finds its pass. */
  fun tryHere(context: Context, person: RoomLookPerson): RoomLookRefusal? {
    if (!person.here) return RoomLookRefusal.NEEDS_PERSON
    // The picture screen asks for the camera permission itself.
    val why = RoomLookPolicy.testRefusal(RoomLookStore.now(context), fromSettings(context).copy(cameraGranted = true))
    if (why == null) RoomLookPass.shared.give(RoomLookTryHere, SystemClock.elapsedRealtime())
    return why
  }

  /** The person just touched Settings, so it is in front. */
  private fun fromSettings(context: Context): RoomLookFacts =
      RoomLookFactsReader(RoomLookAndroidSource(context), { true }, { WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }).read()
}
