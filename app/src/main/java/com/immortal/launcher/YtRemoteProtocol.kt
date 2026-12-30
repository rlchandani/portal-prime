/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONArray
import org.json.JSONObject

/** One command a paired phone sends to `/remote/ytmusic`. */
internal sealed interface YtRemoteCommand {
  /** Commands that can start sound; quiet hours, a routine on screen or a call gate them. */
  val startsPlayback: Boolean get() = false
  /** "Play anyway" after the phone was told about quiet hours (only for [startsPlayback]). */
  val playAnyway: Boolean get() = false

  data class Play(override val playAnyway: Boolean) : YtRemoteCommand {
    override val startsPlayback: Boolean get() = true
  }
  data object Pause : YtRemoteCommand
  data object Next : YtRemoteCommand
  data object Previous : YtRemoteCommand
  data class Seek(val positionMs: Long) : YtRemoteCommand
  /** Skip to queue entry [entryId] and play it. */
  data class Jump(val entryId: Long, override val playAnyway: Boolean) : YtRemoteCommand {
    override val startsPlayback: Boolean get() = true
  }
  data class Remove(val entryId: Long) : YtRemoteCommand
  data class PlayNext(val entryId: Long) : YtRemoteCommand
  /** A search result or history row: play now, keeping the rest of Up next after it. */
  data class PlayTrack(val track: YtTrack, override val playAnyway: Boolean) : YtRemoteCommand {
    override val startsPlayback: Boolean get() = true
  }
  /** Add a song right after the current one ([next]) or at the end. */
  data class QueueTrack(val track: YtTrack, val next: Boolean) : YtRemoteCommand
  data class Sleep(val choice: MusicSleepChoice) : YtRemoteCommand
}

/** How a phone "play" is carried out; see [YtRemoteProtocol.playPlan]. */
internal enum class YtRemotePlayPlan {
  /** The engine already has a current entry. */
  PLAY,
  /** The engine is empty but a saved queue exists (cold process, music screen never opened). */
  RESTORE_THEN_PLAY,
  /** Neither the engine nor the saved queue has anything to play. */
  NOTHING_QUEUED,
}

/** What the room around the player looks like when the phone asks. */
internal data class YtRemoteRoom(
    val quiet: Boolean,
    /** "7:00 AM" while [quiet], else null. */
    val quietUntil: String?,
    val routine: Boolean,
    val inCall: Boolean,
    /** The signed-in YouTube account's name, or null. */
    val account: String?,
    /** STREAM_MUSIC, or null when the audio service is unavailable. */
    val volume: RemoteMedia.VolumeState?,
    /** "Quieter music during quiet hours", or null when that setting is off. */
    val nightCap: MusicNightCap? = null,
)

/**
 * Pure wire format of `/remote/ytmusic` (the official-player queue, [YouTubeMusicEngine]):
 * GET → `{ok, player:{state, room, onScreen, ad, current, positionMs, durationMs, upNext[],
 * upNextTotal, label, repeat, shuffle, halt, signedIn, account, quiet, quietUntil, volume, sleepUntilMs,
 * sleepEndOfSong, nightCap}}`; POST `{cmd: play|pause|next|previous|seek|jump|remove|playnext, positionMs?,
 * entryId?, playAnyway?}`, `{cmd: playtrack, videoId, title, artist, thumb, playAnyway?}`,
 * `{cmd: queuetrack, videoId, title, artist, thumb, position: next|end}`, `{cmd: sleep, minutes: 0|15|30|60|-1}`.
 * Play with nothing in the engine or the saved queue answers `{ok, status: declined, reason: nothing_queued}`.
 */
internal object YtRemoteProtocol {
  /** Up-next rows sent per poll; the phone shows "and N more" beyond this. */
  const val MAX_UP_NEXT = 50
  /** Seek bound (a day) so absurd numbers are refused rather than clamped silently. */
  const val MAX_POSITION_MS = 24L * 60 * 60 * 1000
  /** Bound on text fields copied from track metadata. */
  const val MAX_TEXT = 200
  /** Declined-play reason when neither the engine nor the saved queue has a track. */
  const val REASON_NOTHING_QUEUED = "nothing_queued"
  /** Bound on a thumbnail URL a phone sends; anything else falls back to YouTube's standard one. */
  const val MAX_THUMB = 500
  /** Queue label for songs a phone picked from search or history. */
  const val PHONE_LABEL = "From your phone"

  sealed interface Decoded {
    data class Ok(val command: YtRemoteCommand) : Decoded
    data class Invalid(val code: String) : Decoded
  }

  fun decode(body: JSONObject): Decoded {
    val playAnyway = body.optBoolean("playAnyway", false)
    return when (body.optString("cmd")) {
      "play" -> Decoded.Ok(YtRemoteCommand.Play(playAnyway))
      "pause" -> Decoded.Ok(YtRemoteCommand.Pause)
      "next" -> Decoded.Ok(YtRemoteCommand.Next)
      "previous" -> Decoded.Ok(YtRemoteCommand.Previous)
      "seek" -> whole(body.opt("positionMs"), 0L..MAX_POSITION_MS)
          ?.let { Decoded.Ok(YtRemoteCommand.Seek(it)) } ?: Decoded.Invalid("invalid_position")
      "jump" -> entry(body) { YtRemoteCommand.Jump(it, playAnyway) }
      "remove" -> entry(body) { YtRemoteCommand.Remove(it) }
      "playnext" -> entry(body) { YtRemoteCommand.PlayNext(it) }
      "playtrack" -> track(body)?.let { Decoded.Ok(YtRemoteCommand.PlayTrack(it, playAnyway)) }
          ?: Decoded.Invalid("invalid_video")
      "queuetrack" -> queueTrack(body)
      "sleep" -> whole(body.opt("minutes"), -1L..MAX_SLEEP_MINUTES)?.let { MusicSleepChoice.fromMinutes(it.toInt()) }
          ?.let { Decoded.Ok(YtRemoteCommand.Sleep(it)) } ?: Decoded.Invalid("invalid_minutes")
      else -> Decoded.Invalid("unknown_cmd")
    }
  }

  private fun queueTrack(body: JSONObject): Decoded {
    val track = track(body) ?: return Decoded.Invalid("invalid_video")
    return when (body.optString("position")) {
      "next" -> Decoded.Ok(YtRemoteCommand.QueueTrack(track, next = true))
      "end" -> Decoded.Ok(YtRemoteCommand.QueueTrack(track, next = false))
      else -> Decoded.Invalid("invalid_position")
    }
  }

  /** A phone-sent song: a valid video id; text capped; only an https thumbnail is kept. */
  private fun track(body: JSONObject): YtTrack? {
    val videoId = body.optString("videoId").takeIf(YtTrack::isValidVideoId) ?: return null
    val thumb = body.optString("thumb").takeIf { it.startsWith("https://") && it.length <= MAX_THUMB }
        ?: MusicShareQueue.thumbnailFor(videoId)
    return YtTrack(videoId, body.optString("title").trim().take(MAX_TEXT).ifBlank { UNTITLED },
        body.optString("artist").trim().take(MAX_TEXT), thumb)
  }

  private const val MAX_SLEEP_MINUTES = 60L
  private const val UNTITLED = "Song"

  /** Why [command] can't apply to [s] (answered as 409), or null. */
  fun conflict(command: YtRemoteCommand, s: YtEngineState): String? {
    fun known(id: Long) = s.queue.entries.any { it.id == id }
    return when (command) {
      // An empty engine may only mean the saved queue isn't loaded yet: [playPlan] decides.
      is YtRemoteCommand.Play -> null
      is YtRemoteCommand.Jump -> if (!known(command.entryId)) "unknown_entry" else null
      is YtRemoteCommand.Remove -> if (!known(command.entryId)) "unknown_entry" else null
      is YtRemoteCommand.PlayNext -> if (!known(command.entryId)) "unknown_entry" else null
      else -> null
    }
  }

  /**
   * After a restart the saved queue stays on disk until the music screen opens, so an empty engine
   * restores it first; only when nothing is saved either is play declined ([nothingQueued]).
   */
  fun playPlan(engineHasCurrent: Boolean, savedHasCurrent: Boolean): YtRemotePlayPlan = when {
    engineHasCurrent -> YtRemotePlayPlan.PLAY
    savedHasCurrent -> YtRemotePlayPlan.RESTORE_THEN_PLAY
    else -> YtRemotePlayPlan.NOTHING_QUEUED
  }

  /** Reply to play with nothing to play; the phone says "Nothing is queued on <room>…". */
  fun nothingQueued(): JSONObject =
      JSONObject().put("ok", true).put("status", "declined").put("reason", REASON_NOTHING_QUEUED)

  /** [nowWallMs] is the same moment as [nowElapsedMs] on the wall clock, which the phone counts the sleep timer by. */
  fun state(s: YtEngineState, nowElapsedMs: Long, room: YtRemoteRoom, nowWallMs: Long = System.currentTimeMillis()): JSONObject {
    val current = s.queue.current
    val playing = MusicV3NowPlaying.from(s, "").playing
    val after = if (current == null) emptyList() else s.queue.entries.drop(s.queue.currentIndex + 1)
    return JSONObject()
        .put("state", if (current == null) "idle" else if (playing) "playing" else "paused")
        .put("room", MusicSharePolicy.roomState(room.quiet, room.routine, room.inCall, playing))
        .put("onScreen", s.foreground)
        .put("ad", current != null && s.isUnknownItem)
        .put("current", current?.let(::entry) ?: JSONObject.NULL)
        .put("positionMs", if (current == null) 0L else MusicV3NowPlaying.livePositionMs(s, nowElapsedMs))
        .put("durationMs", if (current == null) 0L else MusicV3NowPlaying.durationMs(s))
        .put("upNext", JSONArray().also { array -> after.take(MAX_UP_NEXT).forEach { array.put(entry(it)) } })
        .put("upNextTotal", after.size)
        .put("label", s.queue.sourceLabel.take(MAX_TEXT))
        .put("repeat", s.queue.repeat.name.lowercase())
        .put("shuffle", s.queue.isShuffled)
        .put("halt", s.halt?.let(::halt) ?: JSONObject.NULL)
        .put("signedIn", room.account != null)
        .put("account", room.account?.take(MAX_TEXT) ?: JSONObject.NULL)
        .put("quiet", room.quiet)
        .put("quietUntil", room.quietUntil?.takeIf { room.quiet } ?: JSONObject.NULL)
        .put("volume", room.volume?.toJson() ?: JSONObject.NULL)
        .put("sleepUntilMs", s.sleep?.untilMs?.let { nowWallMs + (it - nowElapsedMs) } ?: JSONObject.NULL)
        .put("sleepEndOfSong", s.sleep?.endOfSong == true)
        .put("nightCap", room.nightCap?.let { JSONObject().put("active", it.active).put("maxLevel", it.maxLevel) }
            ?: JSONObject.NULL)
  }

  private fun entry(e: YtQueueEntry): JSONObject = JSONObject()
      .put("entryId", e.id)
      .put("videoId", e.track.videoId)
      .put("title", e.track.title.take(MAX_TEXT))
      .put("artist", e.track.artist.take(MAX_TEXT))
      .put("thumb", e.track.thumbnailUrl.ifBlank { MusicShareQueue.thumbnailFor(e.track.videoId) })
      .put("durationMs", e.track.durationMs ?: JSONObject.NULL)
      .put("unplayable", e.unplayableReason?.take(MAX_TEXT) ?: JSONObject.NULL)

  private fun halt(h: YtHalt): JSONObject {
    val code = when (h) {
      YtHalt.EndOfQueue -> "end_of_queue"
      is YtHalt.TooManyFailures -> "too_many_failures"
      is YtHalt.PlayerError -> "player_error"
      YtHalt.PlayerUnavailable -> "player_unavailable"
    }
    return JSONObject().put("code", code).put("title", MusicV3NowPlaying.haltMessage(h).title)
  }

  private fun entry(body: JSONObject, make: (Long) -> YtRemoteCommand): Decoded =
      whole(body.opt("entryId"), 1L..Long.MAX_VALUE)?.let { Decoded.Ok(make(it)) } ?: Decoded.Invalid("invalid_entry")

  /** Integer JSON numbers only (no strings, no fractions) within [range]. */
  private fun whole(value: Any?, range: LongRange): Long? = when (value) {
    is Int -> value.toLong()
    is Long -> value
    else -> null
  }?.takeIf { it in range }
}
