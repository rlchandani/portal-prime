/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis

import com.immortal.launcher.DinnerBook
import com.immortal.launcher.DinnerCall
import com.immortal.launcher.DinnerMessage
import com.immortal.launcher.DinnerPeer
import com.immortal.launcher.DinnerPresets
import com.immortal.launcher.DinnerRow
import com.immortal.launcher.DinnerSend
import com.immortal.launcher.DinnerStatus
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * `hearthpane.announce` for Jarvis: "announce dinner's ready" goes out as a Call everyone card to every other Portal
 * in the home, or to one named room, over the signed household bus (in-home LAN only). Short text, no audio: each
 * receiving Portal chimes and speaks it with its own voice, and during its quiet hours shows the card silently.
 * The reply says who showed it and who didn't answer, from the rooms' own answers to this send.
 * Arguments are untrusted (model output). Pure apart from its seams, so every rule is JVM-tested.
 */
internal class HearthpaneAnnounce(
    private val ready: () -> Boolean,
    private val selfId: () -> String?,
    private val selfName: () -> String,
    private val peers: () -> List<DinnerPeer>,
    /** Sends [message] to [rooms] (null = every other Portal); null when this Portal isn't set up. */
    private val send: (message: DinnerMessage, rooms: List<String>?) -> DinnerSend?,
    /**
     * Waits (at most [maxMs], off the main thread) for the rooms' answers to a send, but not for the [lost] rooms once
     * the others have answered; null when it couldn't wait.
     */
    private val await: (sendId: String, lost: Set<String>, maxMs: Long) -> DinnerSend?,
    private val nowMs: () -> Long,
    /** How long Jarvis has been waiting for this call already ([ToolCallClock]). */
    private val elapsedMs: () -> Long = { 0L },
    /** Ask the other Portals to say who they are, so a room missing now is known next time. */
    private val hello: () -> Unit = {},
) {
  fun invoke(argsJson: String?): JSONObject {
    val args = try { JSONObject(argsJson ?: "{}") } catch (_: JSONException) { return error("arguments must be a JSON object") }
    return runCatching { announce(args) }.getOrElse { error("announcements unavailable") }
  }

  private fun announce(args: JSONObject): JSONObject {
    val text = (args.opt("message") as? String)?.trim().orEmpty()
    if (text.isEmpty()) return error("message is required: what to announce, e.g. Dinner's ready")
    val message = messageFor(text)
        ?: return error("too long for an announcement: say it in ${DinnerMessage.MAX_CUSTOM} characters or fewer")
    if (!ready()) return notSetUp()
    val self = selfId() ?: return notSetUp()
    val others = peers().filter { it.id != self }
    val room = args.opt("room") as? String
    val targets = if (RoomMatch.meansAll(room)) null else when (val picked = pick(room!!, others)) {
      is Pick.One -> listOf(picked.peer)
      is Pick.Reply -> return picked.reply
    }
    if (others.isEmpty()) {
      hello()
      return JSONObject().put("ok", false).put("message", "No other Portals have answered yet, so there's nobody to " +
          "announce to. Check the other Portals are on and try again in a moment.")
    }
    if (AnnounceAnswers.budgetMs(elapsedMs()) <= 0) return JSONObject().put("ok", false).put("message", "Not sent, still starting.")
    val sent = send(message, targets?.map { it.id }) ?: return notSetUp()
    if (sent.rows.isNotEmpty() && sent.rows.all { it.status == DinnerStatus.NOT_SET_UP }) return notSetUp()
    // It's out now. A failure from here on must not read as "not sent": Jarvis would announce it a second time.
    val lost = if (targets != null) emptySet() else longUnheard(others)
    val waitMs = AnnounceAnswers.budgetMs(elapsedMs())
    val result = runCatching {
      if (AnnounceAnswers.settled(sent, lost)) sent else await(sent.id, lost, waitMs)
    }.getOrNull()
        ?: return JSONObject().put("ok", true).put("message", "Sent, but I can't tell which rooms got it.")
    return answer(message, result.rows, lost, cutShort = waitMs < DinnerCall.ANSWER_WINDOW_MS)
  }

  /** Portals silent for a week, probably gone for good: they get the announcement, but nobody waits for them. */
  private fun longUnheard(others: List<DinnerPeer>): Set<String> {
    val now = nowMs()
    return others.filter { now - it.seenMs > LOST_AFTER_MS }.map { it.id }.toSet()
  }

  private sealed interface Pick {
    data class One(val peer: DinnerPeer) : Pick
    data class Reply(val reply: JSONObject) : Pick
  }

  private fun pick(room: String, others: List<DinnerPeer>): Pick {
    if (RoomMatch.norm(room) == RoomMatch.norm(selfName())) return Pick.Reply(JSONObject().put("ok", false)
        .put("message", "That's this room. Name another room, or leave it out for every room."))
    val name = RoomMatch.find(room, others.map { it.name }) ?: run {
      hello()
      val known = others.map { it.name }
      return Pick.Reply(JSONObject().put("needs_room", true).put("message", "I don't know a room called " +
          "${room.trim().take(MAX_ROOM)}. " + if (known.isEmpty()) "No other Portals have answered yet."
          else "Ask which room: ${(known + "every room").joinToString(", ")}.").put("rooms", JSONArray(known)))
    }
    return Pick.One(others.first { it.name == name })
  }

  /**
   * The reply once the rooms have answered, or had their time to. `ok` is false only when every room has announcements
   * off; a silent room (unless it's one of the [lost]) makes `delivered` false instead, because a repeat would play
   * twice in the rooms that got it. After a wait [cutShort], a room still sending may yet answer: that's unknown, not silent.
   */
  private fun answer(message: DinnerMessage, rows: List<DinnerRow>, lost: Set<String>, cutShort: Boolean): JSONObject {
    val off = rows.filter { it.status == DinnerStatus.BLOCKED }.map { it.roomName }
    val (silentRows, shownRows) = rows.filter { it.status != DinnerStatus.BLOCKED }
        .partition { it.status.failed || it.status == DinnerStatus.SENDING }
    val (openRows, noAnswerRows) = silentRows.filter { it.roomId !in lost }
        .partition { cutShort && it.status == DinnerStatus.SENDING }
    val open = openRows.map { it.roomName }
    val silent = noAnswerRows.map { it.roomName }
    val shown = shownRows.map { it.roomName }
    val quiet = shownRows.filter { it.status == DinnerStatus.QUIET }.map { it.roomName }
    val unheard = shownRows.filter { it.status == DinnerStatus.SHOWN }.map { it.roomName }
    val parts = buildList {
      if (shown.isNotEmpty()) {
        if (silent.isEmpty() && open.isEmpty() && off.isEmpty()) {
          add("Announced to ${if (shown.size == 1) "the ${shown[0]}" else "${shown.size} rooms"}: ${message.text}.")
        } else add("Shown in ${theRooms(shown)}.")
      }
      if (shown.isNotEmpty() && silent.isNotEmpty()) {
        add("${theRooms(silent).replaceFirstChar { it.uppercase() }} didn't answer.")
      } else if (silent.size == 1 || silent.isNotEmpty() && (off.isNotEmpty() || open.isNotEmpty())) {
        add("Sent, but ${theRooms(silent)} didn't answer.")
      } else if (shown.isEmpty() && off.isEmpty() && open.isEmpty()) {
        add(if (cutShort && silent.isEmpty()) "Sent, but I can't tell yet which rooms got it." else "Sent, but no room answered.")
      }
      if (open.isNotEmpty()) {
        add("${if (isEmpty()) "Sent, but " else ""}I can't tell yet whether ${theRooms(open)} got it.")
      }
      if (quiet.isNotEmpty()) add("Quiet hours in ${quiet.joinToString(", ")}: the card shows there without sound.")
      if (unheard.isNotEmpty()) add("Shown without sound in ${theRooms(unheard)}.")
      if (off.isNotEmpty()) add("${off.joinToString(", ")} turned announcements off, so it won't show there.")
    }
    val allOff = rows.isNotEmpty() && off.size == rows.size
    val reply = JSONObject().put("ok", !allOff).put("message", parts.joinToString(" ")).put("rooms", JSONArray(shown))
    return if (allOff) reply else reply.put("delivered", shown.isNotEmpty() && silent.isEmpty() && open.isEmpty())
  }

  /** "the Kitchen", "the Kitchen and the Office", "the Den, the Kitchen and the Office". */
  private fun theRooms(names: List<String>): String {
    val each = names.map { "the $it" }
    return if (each.size < 2) each.joinToString() else "${each.dropLast(1).joinToString(", ")} and ${each.last()}"
  }

  private fun notSetUp() = JSONObject().put("ok", false).put("message",
      "Announcements aren't set up on this Portal yet. Set up Call everyone from Portal Toolkit.")

  private fun error(message: String) = JSONObject().put("error", message)

  companion object {
    const val NAME = "hearthpane.announce"
    private const val MAX_ROOM = 40
    private const val LOST_AFTER_MS = 7 * 24 * 60 * 60 * 1000L

    /** A preset when the words are one ("dinner is ready" → the Dinner's ready card); else short custom text. */
    fun messageFor(text: String): DinnerMessage? {
      val said = presetKey(text)
      val preset = DinnerPresets.all.firstOrNull { presetKey(it.text) == said } ?: ALIASES[said]?.let(DinnerPresets::byId)
      return preset?.let { DinnerMessage.preset(it.id) } ?: DinnerMessage.custom(text.trimEnd('.', '!'))
    }

    private fun presetKey(text: String) = text.lowercase().replace('’', '\'').replace(Regex("[^a-z0-9' ]+"), " ")
        .replace(Regex("\\s+"), " ").trim()

    private val ALIASES = mapOf("dinner is ready" to "dinner", "dinner time" to "dinner", "dinner's ready everyone" to "dinner",
        "time for bed" to "bed", "bed time" to "bed", "come down" to "down", "come downstairs please" to "down")
  }
}

/** The wait for the rooms' answers to one announcement. */
internal object AnnounceAnswers {
  /** A little over DinnerCall's 3 s answer window, which normally ends the wait; inside Jarvis's 5 s tool timeout. */
  const val MAX_WAIT_MS = 3_300L
  /** When the reply must be on its way, counted from the start of the call: Jarvis gives up at 5 s. */
  private const val REPLY_BY_MS = 4_500L

  /** How long this call may still wait; 0 or less = too late even to send, as Jarvis would report a failure. */
  fun budgetMs(elapsedMs: Long): Long = minOf(MAX_WAIT_MS, REPLY_BY_MS - elapsedMs)

  /**
   * Nothing left to wait for: every room has a result, the [lost] ones aside unless there are no others. A send
   * without rooms waits for whoever answers.
   */
  fun settled(send: DinnerSend, lost: Set<String> = emptySet()): Boolean {
    val counted = send.rows.filter { it.roomId !in lost }.ifEmpty { send.rows }
    return counted.isNotEmpty() && counted.none { it.status == DinnerStatus.SENDING }
  }

  /**
   * Blocks until send [id] is [settled], at most [maxMs], and returns the send as it stands then.
   * Never blocks the main thread ([onMain]), which closes the answer window itself: null there, as after an interrupt.
   */
  fun await(book: StateFlow<DinnerBook>, id: String, onMain: Boolean, maxMs: Long, lost: Set<String> = emptySet()): DinnerSend? {
    if (onMain) return null
    return try {
      runBlocking { withTimeoutOrNull(maxMs) { book.first { b -> b.find(id)?.let { settled(it, lost) } ?: true } } }
      book.value.find(id)
    } catch (_: InterruptedException) {
      Thread.currentThread().interrupt()
      null
    }
  }
}

/**
 * How long the tool call on this thread has been running, the wait for a starting launcher included. The provider
 * answers a call on one binder thread from start to end, so a tool deep inside can ask without it being handed down.
 */
internal class ToolCallClock(private val nanos: () -> Long = System::nanoTime) {
  private val started = ThreadLocal<Long?>()

  /** Runs [prepare], then [answer], with the clock running from before [prepare]. */
  fun <T> timed(prepare: () -> Unit, answer: () -> T): T {
    started.set(nanos())
    try {
      prepare()
      return answer()
    } finally { started.remove() }
  }

  /** 0 outside a call. */
  fun elapsedMs(): Long = started.get()?.let { (nanos() - it) / 1_000_000 } ?: 0L

  companion object {
    val provider = ToolCallClock()
  }
}
