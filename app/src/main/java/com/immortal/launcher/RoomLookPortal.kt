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

/** What Settings shows about the pairing. [kept]: there is something to forget. [readable]: false while the store can't be read. */
internal data class RoomLookSetup(val paired: Boolean, val kept: Boolean, val readable: Boolean) {
  companion object {
    fun of(store: RoomLookRepository): RoomLookSetup {
      val state = store.state
      val readable = store.readable
      return RoomLookSetup(state.pairing != null, !readable || state.pairing != null || state.owedCards.isNotEmpty(), readable)
    }
  }
}

/**
 * This Portal's one [RoomLookGate], for the settings page and the "Pictures allowed until" line. The calls that read the
 * store, the facts or Home Assistant belong on a worker thread.
 */
internal object RoomLookPortal {
  @Volatile private var gate: RoomLookGate? = null
  private val allowedState = MutableStateFlow(false)
  /** May pictures be asked for? So Home and the photo frame do nothing at all while this is off. */
  val allowed: StateFlow<Boolean> = allowedState.asStateFlow()

  private fun gate(context: Context): RoomLookGate = gate ?: synchronized(this) {
    gate ?: RoomLookGate(RoomLookStore.repository(context)) { allowedState.value = false }.also { gate = it }
  }

  fun setup(context: Context): RoomLookSetup = RoomLookSetup.of(RoomLookStore.repository(context))

  /** What can be paired, from the Home Assistant this Portal is connected to. */
  fun find(context: Context): RoomLookFound = RoomLookFinder().find(HaConfig.baseUrl(context), HaConfig.token(context))

  /** Null when paired: [button], pressed by [user], may ask once pictures are allowed. */
  fun pair(context: Context, found: RoomLookFound.Choices, button: RoomLookChoice, user: RoomLookChoice,
           person: RoomLookPerson): RoomLookRefusal? {
    if (RoomLookPairing.mark(HaConfig.baseUrl(context), HaConfig.token(context)) != found.haMark) return RoomLookRefusal.HA_CHANGED
    val pairing = RoomLookPairing.of(found.target, user.id, found.haMark, button.id) ?: return RoomLookRefusal.NOT_PAIRED
    return gate(context).pair(pairing, person)
  }

  /** Anyone may, also when the store's key is lost. */
  fun forget(context: Context): RoomLookForgotten = gate(context).forget { }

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
