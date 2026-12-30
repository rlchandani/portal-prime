/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONArray
import org.json.JSONObject

/**
 * Wire and storage forms of [MusicPlay]. Household messages must fit one UDP datagram
 * ([HouseholdMessage.MAX_WIRE_CHARS]), so text is capped and a long thumbnail URL is dropped
 * (receivers fall back to YouTube's standard thumbnail). Everything decoded is validated.
 */
internal object MusicHistoryCodec {
  /** Household message: one new (or replayed) entry. */
  const val PLAYED = "music_played"
  /** Household message: `{action: clear, at}` or `{action: remove, v}`. */
  const val CHANGE = "music_history"
  const val ACTION_CLEAR = "clear"
  /** A clear sent again; Portals that would apply it every time don't know this action and ignore it. */
  const val ACTION_CLEAR_AGAIN = "clear_again"
  const val ACTION_REMOVE = "remove"

  const val MAX_TITLE = 120
  const val MAX_ARTIST = 80
  const val MAX_THUMB = 300
  const val MAX_ROOM = 40
  /** A play claiming to be further in the future than this is refused (clock skew allowance). */
  const val MAX_FUTURE_MS = 5 * 60_000L

  /** A household change other than a new play. */
  sealed interface Change {
    data class Clear(val atMs: Long) : Change
    /** For a Portal that was off at [Clear]; applied at most once. */
    data class ClearAgain(val atMs: Long) : Change
    data class Remove(val videoId: String) : Change
  }

  fun encodeWire(play: MusicPlay): JSONObject = JSONObject()
      .put("v", play.videoId)
      .put("t", play.title.take(MAX_TITLE))
      .put("a", play.artist.take(MAX_ARTIST))
      .put("th", play.thumb.takeIf { it.length <= MAX_THUMB }.orEmpty())
      .put("at", play.playedAtMs)
      .put("r", play.room.take(MAX_ROOM))

  fun decodeWire(body: JSONObject, nowMs: Long): MusicPlay? {
    val videoId = body.optString("v")
    val at = (body.opt("at") as? Number)?.toLong() ?: return null
    if (!YtTrack.isValidVideoId(videoId) || at <= 0L || at > nowMs + MAX_FUTURE_MS) return null
    val thumb = body.optString("th").takeIf { it.length <= MAX_THUMB && it.startsWith(HTTPS) }.orEmpty()
    // Shown as-is on every Portal and phone: drop control/format characters (e.g. bidi overrides).
    return MusicPlay(videoId, DinnerMessage.cleanText(body.optString("t"), MAX_TITLE).orEmpty(),
        DinnerMessage.cleanText(body.optString("a"), MAX_ARTIST).orEmpty(), thumb, at,
        DinnerWire.cleanName(body.optString("r"))?.take(MAX_ROOM).orEmpty())
  }

  fun encodeChange(change: Change): JSONObject = when (change) {
    is Change.Clear -> JSONObject().put("action", ACTION_CLEAR).put("at", change.atMs)
    is Change.ClearAgain -> JSONObject().put("action", ACTION_CLEAR_AGAIN).put("at", change.atMs)
    is Change.Remove -> JSONObject().put("action", ACTION_REMOVE).put("v", change.videoId)
  }

  private fun time(body: JSONObject): Long? = (body.opt("at") as? Number)?.toLong()?.takeIf { it > 0L }

  fun decodeChange(body: JSONObject): Change? = when (body.optString("action")) {
    ACTION_CLEAR -> time(body)?.let { Change.Clear(it) }
    ACTION_CLEAR_AGAIN -> time(body)?.let { Change.ClearAgain(it) }
    ACTION_REMOVE -> body.optString("v").takeIf(YtTrack::isValidVideoId)?.let { Change.Remove(it) }
    else -> null
  }

  /** Stored list (newest first). */
  fun encodeList(history: List<MusicPlay>): String =
      JSONArray().also { array -> history.forEach { array.put(encodeWire(it)) } }.toString()

  /** A damaged row costs only itself. Plays from the future are left out, but not by a clock that is behind at boot. */
  fun decodeList(text: String?, nowMs: Long): List<MusicPlay> {
    val latest = if (nowMs < SavedRows.CLOCK_SET_MS) Long.MAX_VALUE else nowMs + MAX_FUTURE_MS
    return MusicHistory.mergeAll(emptyList(), readList(text).rows.filter { it.playedAtMs <= latest })
  }

  /** Every play that can be read, whenever it was. */
  fun readList(text: String?): SavedRows.Read<MusicPlay> = SavedRows.read(text) { decodeWire(it, Long.MAX_VALUE - MAX_FUTURE_MS) }

  /** Phone row (`/remote/ytmusic/history`); a missing thumbnail becomes YouTube's standard one. */
  fun phoneJson(play: MusicPlay): JSONObject = JSONObject()
      .put("videoId", play.videoId)
      .put("title", play.title)
      .put("artist", play.artist)
      .put("thumb", play.thumb.ifBlank { MusicShareQueue.thumbnailFor(play.videoId) })
      .put("playedAtMs", play.playedAtMs)
      .put("room", play.room)

  private const val HTTPS = "https://"
}
