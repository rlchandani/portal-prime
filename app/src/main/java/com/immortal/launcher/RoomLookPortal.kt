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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * What Settings shows about the pairing. [kept]: there is something to forget. [readable]: false while the store can't be
 * read. [changed]: a pairing is stored for another Home Assistant or token than the saved one, so it isn't [paired].
 */
internal data class RoomLookSetup(val paired: Boolean, val kept: Boolean, val readable: Boolean, val changed: Boolean = false) {
  companion object {
    /** [haMark] is [RoomLookPairing.mark] of what is saved now. */
    fun of(store: RoomLookRepository, haMark: String?): RoomLookSetup {
      val state = store.state
      val readable = store.readable
      val pairing = state.pairing
      val changed = pairing != null && pairing.haMark != haMark
      return RoomLookSetup(pairing != null && !changed, !readable || pairing != null || state.owedCards.isNotEmpty(), readable, changed)
    }
  }
}

/**
 * The parts that belong together, made when they are first needed: the store, the sender, the gate and, only while
 * pictures are allowed, the listener.
 */
private class RoomLookParts(private val app: Context, private val onEnded: () -> Unit) {
  private val store = RoomLookStore.repository(app)
  private val later = RoomLookLater()
  val sender = RoomLookSender(store, later::run)
  val gate = RoomLookGate(store) { ended() }
  private val onPress = RoomLookOnPress(app, gate, sender)
  private val watch = RoomLookWatch {
    RoomLookListener(line = { RoomLookLine.of(store.state.pairing, HaConfig.baseUrl(app), HaConfig.token(app)) },
        stillAllowed = { gate.stillAllowed(RoomLookStore.now(app), RoomLookPortal.facts(app)) },
        onPress = onPress::pressed,
        onReady = { later.run(0L) { sender.sendOwedCards() } }, // the network works again; apart, as a post may be under way
        onGiveUp = gate::stop).start()
  }

  /** After a yes from [gate]. */
  fun listen() = watch.start()

  /** Under the gate's lock: quick, and never waits. */
  fun ended() {
    watch.stop()
    sender.cancelPicture()
    onEnded()
  }
}

/**
 * This Portal's room picture, for the settings page and the "Pictures allowed until" line. Nothing here runs until
 * someone at the Portal pairs it, and nothing listens until someone allows pictures. The calls that read the store, the
 * facts or Home Assistant belong on a worker thread.
 */
internal object RoomLookPortal {
  @Volatile private var parts: RoomLookParts? = null
  private val allowedState = MutableStateFlow(false)
  /** May pictures be asked for? So Home, the photo screen and the screensaver do nothing at all while this is off. */
  val allowed: StateFlow<Boolean> = allowedState.asStateFlow()

  private fun parts(context: Context): RoomLookParts = parts ?: synchronized(this) {
    parts ?: RoomLookParts(context.applicationContext) { allowedState.value = false }.also { parts = it }
  }

  /**
   * Once per app start. If this Portal ever stored something, a Home Assistant may still show the last picture from
   * before the restart. Everywhere else this looks for one file and is done.
   */
  fun afterStart(context: Context) {
    if (!RoomLookStore.exists(context)) return
    CoroutineScope(Dispatchers.IO).launch { parts(context).sender.sendOwedCards() }
  }

  fun setup(context: Context): RoomLookSetup = RoomLookSetup.of(RoomLookStore.repository(context),
      RoomLookPairing.mark(HaConfig.baseUrl(context), HaConfig.token(context)))

  /** What can be paired, from the Home Assistant this Portal is connected to. */
  fun find(context: Context): RoomLookFound = RoomLookFinder().find(HaConfig.baseUrl(context), HaConfig.token(context))

  /** Null when paired: [button], pressed by [user], may ask once pictures are allowed. */
  fun pair(context: Context, found: RoomLookFound.Choices, button: RoomLookChoice, user: RoomLookChoice,
           person: RoomLookPerson): RoomLookRefusal? {
    if (RoomLookPairing.mark(HaConfig.baseUrl(context), HaConfig.token(context)) != found.haMark) return RoomLookRefusal.HA_CHANGED
    val pairing = RoomLookPairing.of(found.target, user.id, found.haMark, button.id) ?: return RoomLookRefusal.NOT_PAIRED
    return parts(context).gate.pair(pairing, person)
  }

  /** Anyone may, also when the store's key is lost. Takes up to [RoomLookSender.LAST_CARDS_WAIT_MS]. */
  fun forget(context: Context): RoomLookForgotten = parts(context).let { p -> p.gate.forget { p.sender.lastCards(it) } }

  /** Who is touching the screen right now ([RoomLookPerson]). Ask at the touch, not later. */
  fun person(held: Boolean): RoomLookPerson = RoomLookPerson(held, CallInPerson.confirmed(System.currentTimeMillis()),
      SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime())

  /** Null when pictures are allowed now; from then on this Portal listens. */
  fun allow(context: Context, time: RoomLookTime, person: RoomLookPerson): RoomLookRefusal? {
    // A request can't ask for it: Android's question would come from nowhere.
    if (!WhosThereCamera.granted(context)) return RoomLookRefusal.NO_CAMERA_PERMISSION
    val p = parts(context)
    val facts = facts(context)
    p.gate.allow(time, RoomLookStore.now(context), person, facts)?.let { return it }
    allowedState.value = true
    p.listen()
    // Turned off in between: that end came before there was anything to stop.
    if (p.gate.allowedUntil(RoomLookStore.now(context), facts.quiet, facts.zone) == null) p.ended()
    return null
  }

  /** Off. Anyone may, from anywhere on the page. */
  fun stop() { parts?.gate?.stop() }

  /** "Pictures allowed until 6:00 PM", or null when they aren't. */
  fun line(context: Context): String? {
    if (!allowedState.value) return null
    val quiet = runCatching { RoomLookAndroidSource.quiet(context) }.getOrNull()
    val zone = ZoneId.systemDefault()
    val until = parts?.gate?.allowedUntil(RoomLookStore.now(context), quiet, zone)
    if (until == null) allowedState.value = false
    return until?.let { RoomLookCopy.allowedUntil(it, zone, DateFormat.is24HourFormat(context)) }
  }

  /** "Try a picture here". Null when the screen may be started now: it finds its pass. */
  fun tryHere(context: Context, person: RoomLookPerson): RoomLookRefusal? {
    if (!person.here) return RoomLookRefusal.NEEDS_PERSON
    // The picture screen asks for the camera permission itself.
    val why = RoomLookPolicy.testRefusal(RoomLookStore.now(context), facts(context).copy(cameraGranted = true))
    if (why == null) RoomLookPass.shared.give(RoomLookTryHere, SystemClock.elapsedRealtime())
    return why
  }

  /** For someone who just touched Settings, so it is in front; and for the listener, which only looks at the permission. */
  internal fun facts(context: Context): RoomLookFacts =
      RoomLookFactsReader(RoomLookAndroidSource(context), { true }, { WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }).read()
}
