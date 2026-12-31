/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/** What a tap must do where it may not just turn round whatever is found. [ON]: on or open, [OFF]: off or closed. */
internal enum class HaAim { ON, OFF, STOP }

/** What became of a request. [LOST]: no reply, or a server error; it may well have been carried out. */
internal enum class HaReply { DONE, REFUSED, LOST }

/**
 * What the Home Assistant card may claim about each pinned entity: the last answer, a tap on its way, and a tap
 * that failed. Pure; [HaTileRunner] feeds it. [clock] orders taps and reads, so an answer to a read that began
 * before a tap never overwrites that tap.
 */
internal data class HaTileTruth(
    val connection: Long = 0L,
    val clock: Long = 0L,
    private val since: Long = 0L,
    private val tiles: Map<String, Tile> = emptyMap(),
    /** The entities that have a tile now; null while nobody said. Only these are remembered. */
    private val shown: Set<String>? = null,
) {
  /** [want] is null where a tap has no On or Off to promise: scenes, locks, covers, a state never read. */
  internal data class Tap(
      val id: Long,
      val sent: Boolean?,
      val want: Boolean?,
      val sending: Boolean,
      val before: String?,
      val follows: Long? = null,
      /** The reply was lost. */
      val unsure: Boolean = false,
      /** When it was sent, and when the person last changed [want], in elapsed ms. */
      val sentAt: Long = 0L,
      val wantedAt: Long = sentAt,
      /** No reply for [SLOW_MS]. */
      val slow: Boolean = false,
  )

  internal enum class Note { NOT_DONE, NO_CHANGE, NO_ANSWER, NOT_FROM_HERE }

  internal data class Failed(val tapId: Long, val want: Boolean?, val before: String?, val note: Note)

  internal data class Tile(
      val last: HaClient.EntityState? = null,
      val missed: Int = 0,
      val tap: Tap? = null,
      val failed: Failed? = null,
      val changedAt: Long = 0L,
      val readAt: Long = 0L,
  )

  /** [dim]: the value is old, the last reads failed. */
  data class View(val status: String, val on: Boolean, val dim: Boolean, val failed: Boolean)

  private fun tile(id: String) = tiles[id] ?: Tile()

  private fun with(id: String, tile: Tile, now: Long = clock) = copy(clock = now, tiles = tiles + (id to tile))

  fun last(id: String): HaClient.EntityState? = tiles[id]?.last

  /** Another server or key: nothing known so far counts any more, nor any answer still on its way. */
  fun forConnection(revision: Long): HaTileTruth =
      if (revision == connection) this
      else HaTileTruth(connection = revision, clock = clock + 1, since = clock + 1, shown = shown)

  /**
   * The card has tiles for [ids] and no others. One that left is not asked for any more, so all about it is
   * forgotten, with the answers still on their way: when it is back it starts as unknown.
   */
  fun showing(ids: List<String>): HaTileTruth {
    val now = ids.toSet()
    if (now == shown) return this
    val left = (tiles.keys + shown.orEmpty()) - now
    return copy(clock = clock + 1, shown = now, tiles = tiles + left.associateWith { Tile(changedAt = clock + 1) })
  }

  /** Marks the start of a read; hand the new [clock] back to [read]. */
  fun startRead(): HaTileTruth = copy(clock = clock + 1)

  /**
   * A second tap while the first is on its way only changes what is wanted; see [answered]. While the tile says
   * "Sending…" it shows no state to turn round, so a tap then does nothing. [to]: what the person agreed to, where
   * there was a question.
   */
  fun tap(id: String, at: Long, to: Boolean? = null): HaTileTruth {
    val tile = tile(id)
    val tap = tile.tap
    if (waitsLong(tile)) return this
    if (tap != null && tap.sending) {
      return if (tap.want == null) this
          else with(id, tile.copy(tap = tap.copy(want = to ?: !tap.want, wantedAt = at), failed = null))
    }
    val shown = tap?.want ?: tile.last?.takeIf { knowsOnOff(it) }?.on
    val want = if (promisesOnOff(id)) to ?: shown?.let { !it } else null
    val now = clock + 1
    return with(id, tile.copy(tap = Tap(now, want, want, sending = true, before = tile.last?.rawState, sentAt = at),
        failed = null, changedAt = now), now)
  }

  /** The tap being sent for [id], if any. */
  fun sending(id: String): Long? = tiles[id]?.tap?.takeIf { it.sending }?.id

  /** A tap on [id] is on its way, or nobody knows yet what became of it. */
  fun busy(id: String): Boolean = tiles[id]?.tap?.let { it.sending || it.unsure } == true

  /** The state to ask for with the tap being sent; null when there is none to name. */
  fun asked(id: String): Boolean? = tiles[id]?.tap?.sent

  /** The person's own next tap, made while [tapId] was on its way. Never a repeat of a failed one. */
  fun nextAfter(id: String, tapId: Long): Long? = tiles[id]?.tap?.takeIf { it.sending && it.follows == tapId }?.id

  fun settling(id: String, tapId: Long): Boolean = tiles[id]?.tap?.let { it.id == tapId && !it.sending } == true

  fun failed(id: String, tapId: Long): Boolean = tiles[id]?.failed?.tapId == tapId

  fun unsure(id: String, tapId: Long): Boolean = settling(id, tapId) && tiles[id]?.tap?.unsure == true

  /** A lock is never opened or closed by a tap on Home; the tile says so. */
  fun notFromHere(id: String): HaTileTruth = untouched(id, Note.NOT_FROM_HERE)

  /** Nothing was sent: Home Assistant didn't say what [id] is or how it stands. */
  fun noContact(id: String): HaTileTruth = untouched(id, Note.NO_ANSWER)

  private fun untouched(id: String, note: Note): HaTileTruth {
    val now = clock + 1
    return with(id, tile(id).copy(failed = Failed(now, null, null, note)), now)
  }

  /** The note on [id], by its tap. */
  fun noteId(id: String): Long? = tiles[id]?.failed?.tapId

  /**
   * Time passes for the tap on [id]: without a reply the tile stops claiming a state, and a second tap that still
   * waits is dropped, so nothing switches long after the person asked for it.
   */
  fun tick(id: String, at: Long): HaTileTruth {
    val tile = tile(id)
    val tap = tile.tap ?: return this
    return when {
      tap.want != tap.sent && at - tap.wantedAt >= WAITING_MS -> with(id, dropWaiting(tile, tap))
      !tap.slow && (tap.sending || tap.unsure) && at - tap.sentAt >= SLOW_MS -> with(id, tile.copy(tap = tap.copy(slow = true)))
      else -> this
    }
  }

  /** The page is out of sight: no second tap may be sent from there any more. */
  fun hidden(): HaTileTruth = tiles.entries.fold(this) { truth, (id, tile) ->
    val tap = tile.tap
    if (tap == null || tap.want == tap.sent) truth else truth.with(id, dropWaiting(tile, tap))
  }

  private fun dropWaiting(tile: Tile, tap: Tap) =
      tile.copy(tap = if (tap.sending) tap.copy(want = tap.sent) else null, failed = noAnswer(tap))

  fun answered(id: String, tapId: Long, reply: HaReply, at: Long): HaTileTruth {
    val tile = tile(id)
    val tap = tile.tap?.takeIf { it.id == tapId && it.sending } ?: return this
    val now = clock + 1
    return when (reply) {
      HaReply.REFUSED -> {
        // Tapped again meanwhile: what the person wants now is what it still is.
        val failed = tile.failed ?: if (tap.want == tap.sent) Failed(tapId, tap.sent, tap.before, Note.NOT_DONE) else null
        with(id, tile.copy(tap = null, failed = failed, changedAt = now), now)
      }
      HaReply.LOST -> with(id, tile.copy(
          // A second tap was dropped: its note stays, and the look after it tells the rest.
          tap = if (tile.failed != null) null else tap.copy(sending = false, unsure = true), changedAt = now), now)
      HaReply.DONE -> {
        val last = if (tap.sent == null) tile.last
            else tile.last?.copy(on = tap.sent, rawState = if (tap.sent) "on" else "off")
        val next = when {
          isScene(id) || tile.failed != null -> null
          tap.want != tap.sent -> Tap(now, tap.want, tap.want, sending = true, before = last?.rawState,
              follows = tapId, sentAt = at)
          else -> tap.copy(sending = false)
        }
        val missed = if (tap.sent == null) tile.missed else 0
        with(id, tile.copy(last = last, missed = missed, tap = next, changedAt = now), now)
      }
    }
  }

  /** The reply to [tapId] was lost, the person tapped again meanwhile, and the state can be read again. */
  fun owed(id: String, tapId: Long): Boolean {
    val tile = tile(id)
    val tap = tile.tap ?: return false
    return settling(id, tapId) && tap.want != tap.sent && tile.readAt > tile.changedAt && tile.last?.let { known(it) } == true
  }

  /** Starts the person's second tap if it is [owed]; it asks for a state, so it is right whatever the first one did. */
  fun sendOwed(id: String, tapId: Long, at: Long): HaTileTruth {
    val tile = tile(id)
    val tap = tile.tap ?: return this
    if (!owed(id, tapId)) return this
    val now = clock + 1
    return with(id, tile.copy(tap = Tap(now, tap.want, tap.want, sending = true, before = tile.last?.rawState,
        follows = tapId, sentAt = at), changedAt = now), now)
  }

  /** Nothing more to learn about [tapId]. After a lost reply the tile says that nobody answered. */
  fun gaveUp(id: String, tapId: Long): HaTileTruth {
    val tile = tile(id)
    val tap = tile.tap?.takeIf { it.id == tapId && !it.sending } ?: return this
    return with(id, tile.copy(tap = null, failed = if (tap.unsure) noAnswer(tap) else tile.failed))
  }

  /** A whole round: an entity missing from [answers] could not be read. */
  fun readAll(started: Long, ids: List<String>, answers: List<HaClient.EntityState>): HaTileTruth {
    val byId = answers.associateBy { it.entityId }
    return ids.fold(this) { truth, id ->
      val answer = byId[id]
      if (answer != null) truth.read(id, started, answer)
      else if (!truth.accepts(id, started)) truth
      else truth.with(id, truth.tile(id).let { it.copy(missed = it.missed + 1) })
    }
  }

  /**
   * One answer to a read that began at [started]. Until [lastLook] a device may still be on its way to the state
   * it accepted; after that, what it says is what the tile shows.
   */
  fun read(id: String, started: Long, answer: HaClient.EntityState?, lastLook: Boolean = false): HaTileTruth {
    if (!accepts(id, started)) return this
    val tile = tile(id)
    val tap = tile.tap
    if (answer == null) return if (lastLook && tap != null) gaveUp(id, tap.id) else this
    val seen = tile.copy(last = answer, missed = 0, readAt = started)
    if (tap == null) return with(id, seen.copy(failed = tile.failed?.takeUnless { happenedAfterAll(it, answer) }))
    return when {
      // Another tap waits for this answer; see [owed].
      tap.want != tap.sent -> with(id, seen.copy(tap = tap.takeUnless { lastLook && !known(answer) }))
      endsByItself(id) -> with(id, seen.copy(tap = null,
          failed = if (tap.unsure && tap.want != null && answer.on != tap.want) noAnswer(tap) else null))
      // The reply was lost, but something moved: it worked, and the next tap (stop the cover) must count.
      tap.want == null && tap.unsure && known(answer) && answer.rawState != tap.before -> with(id, seen.copy(tap = null))
      tap.want == null -> if (!lastLook) with(id, seen) else with(id, seen.copy(tap = null,
          failed = when {
            !known(answer) || answer.rawState != tap.before -> null
            tap.unsure -> noAnswer(tap)
            // Many covers report nothing until they have arrived.
            moves(id) -> null
            else -> Failed(tap.id, null, tap.before, Note.NO_CHANGE)
          }))
      arrived(answer, tap.want) -> with(id, seen.copy(tap = null))
      // Not used, so not remembered as read: the last look may have begun before this one.
      !lastLook -> with(id, tile.copy(missed = 0))
      // Without power or out of reach: nobody knows, so the dash says enough. "Idle" speaks for itself too.
      else -> with(id, seen.copy(tap = null,
          failed = if (known(answer) && !isIdle(answer)) Failed(tap.id, tap.want, tap.before, Note.NOT_DONE) else null))
    }
  }

  /** The few seconds of "Didn't switch" for [tapId] are over. */
  fun noteOver(id: String, tapId: Long): HaTileTruth =
      if (failed(id, tapId)) with(id, tile(id).copy(failed = null)) else this

  fun view(id: String): View {
    val tile = tile(id)
    val want = tile.tap?.want
    val last = tile.last
    val waits = waitsLong(tile)
    val on = !waits && (want ?: last?.on ?: false)
    val status = when {
      tile.failed != null -> when (tile.failed.note) {
        Note.NOT_DONE -> if (isScene(id)) "Didn't run" else "Didn't switch"
        Note.NO_CHANGE -> "No change"
        Note.NO_ANSWER -> "No answer"
        Note.NOT_FROM_HERE -> "Not from here"
      }
      waits -> SENDING
      isScene(id) -> "Scene"
      want != null -> if (want) "On" else "Off"
      last == null || !known(last) -> UNKNOWN
      last.on -> "On"
      knowsOnOff(last) -> "Off"
      else -> last.rawState.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }
    return View(status, on, dim = !isScene(id) && last != null && tile.missed >= OLD_AFTER_MISSES,
        failed = tile.failed != null && tile.failed.note != Note.NOT_FROM_HERE)
  }

  /** The value of a read-only tile. */
  fun value(id: String): String =
      last(id)?.takeIf { known(it) }?.displayValue?.ifBlank { UNKNOWN } ?: UNKNOWN

  private fun accepts(id: String, started: Long): Boolean {
    if (shown != null && id !in shown) return false
    val tile = tile(id)
    return started > since && started > tile.changedAt && started >= tile.readAt && tile.tap?.sending != true
  }

  /** A lost reply is not a lost tap: the device may have done it anyway. */
  private fun happenedAfterAll(failed: Failed, answer: HaClient.EntityState): Boolean = when {
    !known(answer) -> false
    failed.want != null -> arrived(answer, failed.want)
    else -> failed.before != null && answer.rawState != failed.before
  }

  companion object {
    const val UNKNOWN = "—"
    const val SENDING = "Sending…"
    const val OLD_AFTER_MISSES = 2
    /** The tile of something kids mode keeps away; the same whatever its state. */
    val NOT_HERE = View("Not from here", on = false, dim = true, failed = false)

    /** Tapping these promises nothing: the tile shows only what was read. */
    private val NEVER_PROMISED = setOf("scene", "cover", "valve")

    private fun domain(id: String) = id.substringBefore('.', "")

    fun isScene(id: String): Boolean = domain(id) == "scene"

    /** By domain alone, so a sensor that can't be read never becomes a switch. */
    fun isReadOnly(id: String): Boolean = HaClient.parseState(JSONObject().put("entity_id", id)).readable

    fun isCover(id: String) = domain(id) == "cover"

    /** Opens and closes: its services have names of their own. */
    fun moves(id: String) = isCover(id) || domain(id) == "valve"

    private fun promisesOnOff(id: String) = domain(id) !in NEVER_PROMISED

    /** Opening a door takes more than one tap on Home. */
    fun isLock(id: String): Boolean = domain(id) == "lock"

    private fun noAnswer(tap: Tap) = Failed(tap.id, tap.want, tap.before, Note.NO_ANSWER)

    /** Without a reply this long, the tile says "Sending…". */
    const val SLOW_MS = 3_000L
    /** A second tap that could not be sent by then is dropped. */
    const val WAITING_MS = 10_000L

    private fun waitsLong(tile: Tile) =
        tile.failed == null && tile.tap?.let { it.slow && (it.sending || it.unsure) } == true

    /** "heat" or "idle" is switched on too, only not called "on"; "paused" is not off. */
    private fun arrived(answer: HaClient.EntityState, want: Boolean) =
        known(answer) && (answer.rawState.lowercase() !in setOf("off", "standby")) == want

    private fun isIdle(answer: HaClient.EntityState) = answer.rawState.equals("idle", ignoreCase = true)

    /** A script is On only while it runs, so Off soon after a tap is no failure. */
    fun endsByItself(id: String) = domain(id) == "script"

    private fun known(state: HaClient.EntityState) = state.rawState.lowercase() !in setOf("", "unknown", "unavailable")

    private fun knowsOnOff(state: HaClient.EntityState) = state.on || state.rawState.equals("off", ignoreCase = true)
  }
}

/**
 * How the card reaches Home Assistant. Each call goes off the main thread by itself and is exactly one request,
 * whatever comes back: a lost reply may belong to a tap that worked.
 */
internal interface HaTileLink {
  /** Entities that could not be read are left out. */
  suspend fun read(ids: List<String>): List<HaClient.EntityState>
  suspend fun runScene(id: String): HaReply
  suspend fun turn(id: String, on: Boolean): HaReply
  /** Only where the state to ask for is not known. */
  suspend fun toggle(id: String): HaReply
  /** Opens, closes or stops a cover or valve. */
  suspend fun move(id: String, to: HaAim): HaReply
}

/** Sends taps and reads, and keeps [truth]. Main thread only. */
internal class HaTileRunner(
    connection: Long,
    private val link: HaTileLink,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    /** Monotonic, in ms. */
    private val time: () -> Long = { System.nanoTime() / 1_000_000 },
) {
  var truth by mutableStateOf(HaTileTruth(connection))
    private set

  fun connectionIs(revision: Long) { truth = truth.forConnection(revision) }

  /** Which entities have a tile; see [HaTileTruth.showing]. */
  fun shows(ids: List<String>) { truth = truth.showing(ids) }

  fun hidden() { truth = truth.hidden() }

  private fun tick(id: String) { truth = truth.tick(id, time()) }

  suspend fun readAll(ids: List<String>) {
    truth = truth.startRead()
    val started = truth.clock
    val answers = link.read(ids)
    truth = truth.readAll(started, ids, answers)
  }

  /** Says for a moment why a tap on [id] did nothing: [kids] mode, or Home Assistant doesn't know its state. */
  suspend fun refuse(id: String, kids: Boolean) {
    truth = if (kids) truth.notFromHere(id) else truth.noContact(id)
    truth.noteId(id)?.let { endNote(id, it) }
  }

  /** [to]: see [HaAim] and [HaCardTaps]. */
  suspend fun tap(id: String, to: HaAim? = null) {
    if (HaTileTruth.isLock(id)) {
      truth = truth.notFromHere(id)
      truth.noteId(id)?.let { endNote(id, it) }
      return
    }
    tick(id)
    val alreadySending = truth.sending(id) != null
    truth = truth.tap(id, time(), to?.let { it == HaAim.ON })
    // The tap already on its way picks up the change of mind when it comes back.
    if (alreadySending) return
    val first = truth.sending(id) ?: return
    val tapId = coroutineScope {
      // A request can hang for many seconds; the tile must not wait for it to say so.
      val ticks = launch {
        while (true) {
          delay(TICK_MS)
          tick(id)
        }
      }
      try { sendAll(id, first, to) } finally { ticks.cancel() }
    }
    if (truth.failed(id, tapId)) endNote(id, tapId)
    if (HaTileTruth.endsByItself(id)) {
      pause(SCRIPT_MS)
      look(id, lastLook = false)
    }
  }

  /** Sends the tap [first] and what the person tapped meanwhile; returns the last one sent. */
  private suspend fun sendAll(id: String, first: Long, to: HaAim?): Long {
    var tapId = first
    while (true) {
      val reply = send(id, to) // before reading truth: it moves on while this waits
      tick(id)
      truth = truth.answered(id, tapId, reply, time())
      if (truth.settling(id, tapId)) {
        settle(id, tapId)
        tick(id)
        truth = truth.sendOwed(id, tapId, time())
      }
      tapId = truth.nextAfter(id, tapId) ?: return tapId
    }
  }

  private suspend fun endNote(id: String, tapId: Long) {
    pause(NOTE_MS)
    truth = truth.noteOver(id, tapId)
    look(id, lastLook = false)
  }

  private suspend fun send(id: String, to: HaAim?): HaReply {
    val want = truth.asked(id)
    return when {
      HaTileTruth.isScene(id) -> link.runScene(id)
      want != null -> link.turn(id, want)
      to != null && HaTileTruth.moves(id) -> link.move(id, to)
      else -> link.toggle(id)
    }
  }

  private suspend fun settle(id: String, tapId: Long) {
    var unanswered = 0
    LOOKS_AFTER_MS.forEachIndexed { index, wait ->
      if (wait > 0) pause(wait)
      tick(id)
      if (!truth.settling(id, tapId) || truth.owed(id, tapId)) return
      unanswered = if (look(id, lastLook = index == LOOKS_AFTER_MS.lastIndex)) 0 else unanswered + 1
      // Neither the tap nor two looks got through: don't claim On for the rest of the 15 s.
      if (unanswered >= 2 && truth.unsure(id, tapId)) truth = truth.gaveUp(id, tapId)
      if (!truth.settling(id, tapId) || truth.owed(id, tapId)) return
    }
    // A round that began after the last look but ended first made that look too old to count.
    truth = truth.gaveUp(id, tapId)
  }

  /** True if Home Assistant answered. */
  private suspend fun look(id: String, lastLook: Boolean): Boolean {
    truth = truth.startRead()
    val started = truth.clock
    val answer = link.read(listOf(id)).firstOrNull()
    truth = truth.read(id, started, answer, lastLook)
    return answer != null
  }

  companion object {
    private const val TICK_MS = 500L
    const val NOTE_MS = 5_000L
    /** Pauses before each look at a device that accepted a tap; slow ones take up to 15 s to report it. */
    val LOOKS_AFTER_MS = listOf(0L, 1_000L, 2_000L, 4_000L, 8_000L)
    /** A short script has ended by then. */
    const val SCRIPT_MS = 3_000L
  }
}
