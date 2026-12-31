/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * A note (or a link held as a note) shared from a phone; [from] is the phone's pairing name. Or, when [isLocal], the
 * note left in this Portal's Tools › Notes ([NoteOnHome]): it has no sender and no other device ever hears of it.
 */
internal data class HomeNote(
    val id: String,
    val from: String,
    val at: Long,
    val text: String? = null,
    val url: String? = null,
    val title: String? = null,
) {
  val isLocal: Boolean get() = isLocalId(id)
  /** The line about the voice memo in Tools › Notes ([MemoOnHome]); the recording itself is not in here. */
  val isMemo: Boolean get() = id.startsWith(MEMO_PREFIX)
  /** What Home's card and strip show, cut to fit. */
  val summary: String get() = text ?: title ?: url.orEmpty()
  /** [summary] on the small Portal's card, which has one line for it when the text is large. */
  val shortSummary: String get() = if (isMemo) MEMO_SHORT else summary
  /** Everything there is to read: a link has its title and its address. */
  val whole: String get() = text ?: listOfNotNull(title, url).joinToString("\n")

  companion object {
    /** A phone or another Portal can't send or name such an id: theirs hold no colon ([SharePayloads]). */
    private const val LOCAL_PREFIX = "tools:"
    private const val MEMO_PREFIX = LOCAL_PREFIX + "memo:"
    const val MEMO_TEXT = "A voice memo is waiting"
    private const val MEMO_SHORT = "Voice memo waiting"

    fun isLocalId(id: String): Boolean = id.startsWith(LOCAL_PREFIX)

    /** "A voice memo is waiting", recorded [at]. [key] must be new for every recording. */
    fun memo(at: Long, key: String): HomeNote = HomeNote(MEMO_PREFIX + key, from = "", at = at, text = MEMO_TEXT)

    /** The Tools note as Home shows it, or null when [text] is blank. [key] must be new for every save. */
    fun local(text: String, at: Long, key: String): HomeNote? {
      val shown = text.trim().take(SharePayloads.MAX_TEXT).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
      return if (shown.isEmpty()) null else HomeNote(LOCAL_PREFIX + key, from = "", at = at, text = shown)
    }
  }
}

/** A note that left Home: dismissed here or on the other Portal, cleared overnight, or taken back. */
internal data class GoneNote(val note: HomeNote, val why: String, val at: Long)

/** Immutable Home-note state. Every operation returns a new value; nothing mutates in place. */
internal data class HomeNotes(
    val active: List<HomeNote> = emptyList(),
    val gone: List<GoneNote> = emptyList(),
    /** Link shares that opened (or were canceled) rather than becoming notes. */
    val links: Map<String, String> = emptyMap(),
) {
  /** Idempotent: a re-sent note keeps one copy, and a note already gone stays gone. */
  fun add(note: HomeNote): HomeNotes {
    if (active.any { it.id == note.id } || gone.any { it.note.id == note.id }) return this
    return copy(active = newestActive(active + note))
  }

  /** The one note from Tools, shown now: an earlier one goes, dismissed or not. Null only takes it away. */
  fun replaceLocal(note: HomeNote?): HomeNotes = replace(note) { it.isLocal && !it.isMemo }

  /** The same for the one line about the voice memo; the written note stays. */
  fun replaceMemo(note: HomeNote?): HomeNotes = replace(note) { it.isMemo }

  private fun replace(note: HomeNote?, earlier: (HomeNote) -> Boolean): HomeNotes {
    val others = copy(active = active.filterNot(earlier), gone = gone.filterNot { earlier(it.note) })
    return if (note == null) others else others.add(note)
  }

  fun dismiss(id: String, now: Long) = leave(id, DISMISSED, now)
  fun retract(id: String, now: Long) = leave(id, RETRACTED, now)

  private fun leave(id: String, why: String, now: Long): HomeNotes {
    val note = active.firstOrNull { it.id == id } ?: return this
    return copy(active = active.filterNot { it.id == id },
        gone = newestGone(listOf(GoneNote(note, why, now)) + gone))
  }

  /** Undo after Dismiss, and "Put back on Home" from Tools. */
  fun undo(id: String): HomeNotes {
    val back = gone.firstOrNull { it.note.id == id } ?: return this
    return copy(active = newestActive(active + back.note), gone = gone.filterNot { it.note.id == id })
  }

  /** Clears every note whose 4:00 AM has passed; the clear time is that 4:00 AM, not "now". */
  fun clearOvernight(now: Long, zone: ZoneId): HomeNotes {
    val due = active.filter { now >= HomeNoteTime.overnightAfter(it.at, zone) }
    if (due.isEmpty()) return this
    return due.fold(this) { acc, note -> acc.leave(note.id, CLEARED, HomeNoteTime.overnightAfter(note.at, zone)) }
  }

  fun withLink(id: String, state: String): HomeNotes = copy(links = (links + (id to state)).entries.toList().takeLast(MAX_GONE).associate { it.key to it.value })

  fun stateOf(id: String): String? = when {
    active.any { it.id == id } -> SHOWN
    else -> gone.firstOrNull { it.note.id == id }?.why ?: links[id]
  }

  /** Recent share ids and their state, newest first, for the phone's `GET /remote/share`. Never the note from Tools. */
  fun recent(): List<Pair<String, String>> =
      (active.map { it.id to SHOWN } + gone.map { it.note.id to it.why }).filterNot { (id, _) -> HomeNote.isLocalId(id) } +
          links.map { it.key to it.value }

  fun toJson(): String = JSONObject()
      .put("active", JSONArray(active.map(::noteJson)))
      .put("gone", JSONArray(gone.map { JSONObject().put("note", noteJson(it.note)).put("why", it.why).put("at", it.at) }))
      .put("links", JSONObject(links as Map<*, *>)).toString()

  companion object {
    const val MAX_ACTIVE = 6
    const val MAX_GONE = 12
    const val SHOWN = "shown"
    const val DISMISSED = "dismissed"
    const val CLEARED = "cleared"
    const val RETRACTED = "retracted"

    /** The limits count phone notes only, so the note from Tools never pushes one out. */
    private fun newestActive(notes: List<HomeNote>): List<HomeNote> {
      val tooMany = notes.filterNot { it.isLocal }.sortedBy { it.at }.dropLast(MAX_ACTIVE)
      return notes.sortedBy { it.at }.filterNot { it in tooMany }
    }

    private fun newestGone(notes: List<GoneNote>): List<GoneNote> {
      val tooMany = notes.filterNot { it.note.isLocal }.drop(MAX_GONE)
      return notes.filterNot { it in tooMany }
    }

    private fun noteJson(n: HomeNote) = JSONObject().put("id", n.id).put("from", n.from).put("at", n.at)
        .put("text", n.text ?: JSONObject.NULL).put("url", n.url ?: JSONObject.NULL).put("title", n.title ?: JSONObject.NULL)

    private fun JSONObject.str(key: String): String? = if (isNull(key)) null else optString(key)

    private fun note(o: JSONObject) = HomeNote(o.getString("id"), o.getString("from"), o.getLong("at"),
        o.str("text"), o.str("url"), o.str("title"))

    fun fromJson(text: String?): HomeNotes = read(text).rows.firstOrNull() ?: HomeNotes()

    /**
     * The saved notes (one row; none when nothing is saved). A damaged note costs only itself, and of a text that
     * breaks off, the notes before the break still count.
     */
    fun read(text: String?): SavedRows.Read<HomeNotes> {
      if (text.isNullOrBlank()) return SavedRows.Read(emptyList(), damaged = false)
      val root = try { JSONObject(text) } catch (_: JSONException) { null }
      fun <T : Any> list(name: String, row: (JSONObject) -> T): SavedRows.Read<T> =
          SavedRows.read(if (root != null) root.optJSONArray(name)?.toString() else afterName(text, name), row)
      val active = list("active", ::note)
      val gone = list("gone") { GoneNote(note(it.getJSONObject("note")), it.getString("why"), it.getLong("at")) }
      val links = root?.optJSONObject("links")?.let { o ->
        o.keys().asSequence().mapNotNull { key -> (o.opt(key) as? String)?.let { key to it } }.toMap() }.orEmpty()
      val damaged = root == null || !root.has("active") || !root.has("gone") || active.damaged || gone.damaged ||
          links.size < (root.optJSONObject("links")?.length() ?: 0)
      return SavedRows.Read(listOf(HomeNotes(active.rows, gone.rows, links)), damaged)
    }

    /** A quote inside a note is saved with a backslash before it, so this only ever finds the name itself. */
    private fun afterName(text: String, name: String): String? =
        text.substringAfter("\"$name\":", "").ifEmpty { null }
  }
}

/**
 * Which note somebody chose to see, and which notes were on Home then ([known]). A note that wasn't is new, or came
 * back, and goes in front of the choice.
 */
internal data class HomeNotePick(val id: String? = null, val known: Set<String> = emptySet())

/** The notes as Home goes through them: newest first, one [front]. Empty while guests are here. */
internal data class HomeNoteDeck(val notes: List<HomeNote> = emptyList(), val front: HomeNote? = null) {
  private val ids: Set<String> get() = notes.map { it.id }.toSet()
  val hasMore: Boolean get() = notes.size > 1

  /** "1 of 3", or null when there is only one. */
  val position: String? get() = if (front == null || !hasMore) null else "${notes.indexOf(front) + 1} of ${notes.size}"

  /** After the last note comes the first. */
  fun next(): HomeNotePick = HomeNotePick(front?.let { after(it.id) }, ids)

  /** [id] leaves: the note after it is seen next, unless another one was in front anyway. */
  fun without(id: String): HomeNotePick = HomeNotePick(if (front?.id == id) after(id) else front?.id, ids - id)

  /** [id] returns, in front. */
  fun putBack(id: String): HomeNotePick = HomeNotePick(id, ids + id)

  private fun after(id: String): String? {
    val at = notes.indexOfFirst { it.id == id }
    return if (at < 0 || !hasMore) null else notes[(at + 1) % notes.size].id
  }

  companion object {
    fun of(active: List<HomeNote>, pick: HomeNotePick, guestsHide: Boolean): HomeNoteDeck {
      if (guestsHide) return HomeNoteDeck()
      val notes = active.sortedByDescending { it.at }
      return HomeNoteDeck(notes,
          notes.firstOrNull { it.id !in pick.known } ?: notes.firstOrNull { it.id == pick.id } ?: notes.firstOrNull())
    }
  }
}

internal object HomeNoteTime {
  private const val CLEAR_HOUR = 4

  /** The next 4:00 AM strictly after [at]: notes are about today. */
  fun overnightAfter(at: Long, zone: ZoneId): Long {
    val local = Instant.ofEpochMilli(at).atZone(zone)
    val sameDay = local.toLocalDate().atTime(CLEAR_HOUR, 0).atZone(zone)
    val next = if (sameDay.toInstant().toEpochMilli() > at) sameDay else sameDay.plusDays(1)
    return next.toInstant().toEpochMilli()
  }

  private fun clock(at: Long, zone: ZoneId, use24: Boolean): String =
      Instant.ofEpochMilli(at).atZone(zone).format(DateTimeFormatter.ofPattern(HouseholdClock.pattern(use24), Locale.US))

  fun byline(note: HomeNote, zone: ZoneId, use24: Boolean): String =
      (if (note.isLocal) "Left here" else "From ${note.from}") + " · ${clock(note.at, zone, use24)}"
}

internal enum class HomeNotePlacement { SLOT, STRIP, HIDDEN }

/** First free slot on page 1; if there isn't one, the greeting-row strip. Customize hides notes. */
internal fun homeNotePlacement(hasNote: Boolean, freeSlotOnFirstPage: Boolean, customizing: Boolean): HomeNotePlacement = when {
  !hasNote || customizing -> HomeNotePlacement.HIDDEN
  freeSlotOnFirstPage -> HomeNotePlacement.SLOT
  else -> HomeNotePlacement.STRIP
}
