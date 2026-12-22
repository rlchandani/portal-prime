/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.Closeable

/** What happened to a request to speak. [code] goes into replies; [message] is for people. */
internal enum class SpeakResult(val code: String, val message: String) {
  QUEUED("queued", "Speaking now, or next in line."),
  OFF("off", "Spoken announcements are off in Settings › Sounds on this Portal."),
  QUIET_HOURS("quiet_hours", "Not spoken: it's quiet hours on this Portal."),
  DO_NOT_DISTURB("do_not_disturb", "Not spoken: Do Not Disturb is on."),
  IN_CALL("in_call", "Not spoken: a call is active."),
  MIC_BUSY("mic_in_use", "Not spoken: something on this Portal is using the microphone."),
  JARVIS_BUSY("jarvis_busy", "Not spoken: Jarvis is listening or speaking."),
  VOLUME_OFF("volume_off", "Not spoken: the volume is at zero."),
  AUDIO_BUSY("audio_busy", "Not spoken: another app is holding the sound."),
  ENGINE_STUCK("engine_not_answering", "Not spoken: the text-to-speech engine on this Portal isn't answering."),
  ENGINE_PAUSED("engine_paused",
      "Not spoken: the text-to-speech engine stopped answering twice in a row, so speech is paused for 10 minutes."),
  NO_ENGINE("no_engine", "This Portal has no text-to-speech engine. Install one, such as Portal TTS from Apps."),
  NO_VOICE("no_voice", "The text-to-speech engine has no voice for this Portal's language."),
  RATE_LIMITED("rate_limited", "Not spoken: too many announcements in the last minute."),
  QUEUE_FULL("queue_full", "Not spoken: too many announcements are already waiting."),
  UNCONFIRMED("unconfirmed", "The Portal took too long to answer; it may still speak."),
}

/** Text made fit to speak. [truncated] when it was longer than [MAX_CHARS]. */
internal data class SpeechText(val text: String, val truncated: Boolean) {
  companion object {
    /** About twenty seconds: an announcement, not an audiobook. */
    const val MAX_CHARS = 280

    /** One line without control characters, cut at a word where possible. Null when nothing is left. */
    fun of(raw: String): SpeechText? {
      val line = raw.take(MAX_CHARS * SCAN_FACTOR).map { if (it.isWhitespace() || it.isISOControl()) ' ' else it }
          .joinToString("").replace(Regex(" +"), " ").trim()
      if (line.isEmpty()) return null
      if (line.length <= MAX_CHARS) return SpeechText(line, truncated = raw.length > MAX_CHARS * SCAN_FACTOR)
      val cut = line.take(MAX_CHARS)
      val word = cut.lastIndexOf(' ')
      return SpeechText((if (word > MAX_CHARS / 2) cut.take(word) else cut.dropLastWhile { it.isHighSurrogate() }).trim(), true)
    }

    private const val SCAN_FACTOR = 4
  }
}

/**
 * The announcements waiting to be spoken, one at a time. Pure: everything it touches is behind
 * [Port], and every call must come from the port's one thread.
 *
 * When [MAX_WAITING] are already waiting the newest is refused, so what was accepted is still said in
 * order. An announcement that waited longer than [MAX_AGE_MS], or whose turn comes during a call,
 * quiet hours or a Jarvis conversation, is dropped rather than said late.
 */
internal class AnnouncementQueue(private val port: Port, private val maxSpeechMs: Long = MAX_SPEECH_MS,
    private val trust: EngineTrust = EngineTrust()) {
  interface Port {
    fun now(): Long
    /** Why nothing may be spoken right now, or null. Asked again for every announcement in turn. */
    fun refusal(): SpeakResult?
    /** Take the sound (music ducks) and pause "Hey Jarvis"; null when the sound can't be had. */
    fun hold(): Closeable?
    /** Speak once; [done] is called exactly once, on the port's thread, also after the returned stop. */
    fun speak(text: String, volume: Float, done: (Boolean) -> Unit): () -> Unit
    fun later(delayMs: Long, block: () -> Unit)
    /** How long a critical alert still pings; nothing is said over it. */
    fun pingLeftMs(): Long = 0L
  }

  private data class Item(val text: String, val volume: Float, val at: Long, val delayMs: Long)

  private val waiting = ArrayDeque<Item>()
  private val accepted = ArrayDeque<Long>()
  private var stopCurrent: (() -> Unit)? = null
  private var hold: Closeable? = null
  private var turn = 0L

  val speaking: Boolean get() = stopCurrent != null
  val waitingCount: Int get() = waiting.size
  /** How the last one ended: "spoken", "failed", "stopped" or "timed_out"; null before the first. Never its text. */
  var lastEnd: String? = null
    private set

  /** [delayMs] leaves room for a chime that plays first. */
  fun offer(text: String, volume: Float, delayMs: Long = 0L): SpeakResult {
    val now = port.now()
    while (accepted.isNotEmpty() && now - accepted.first() >= RATE_WINDOW_MS) accepted.removeFirst()
    if (accepted.size >= MAX_PER_WINDOW) return SpeakResult.RATE_LIMITED
    if (waiting.size >= MAX_WAITING) return SpeakResult.QUEUE_FULL
    if (volume <= 0f) return SpeakResult.VOLUME_OFF
    if (trust.paused(now)) return SpeakResult.ENGINE_PAUSED
    port.refusal()?.let { return it }
    val item = Item(text, volume, now, delayMs)
    if (speaking) waiting.addLast(item) else if (!start(item)) return SpeakResult.AUDIO_BUSY
    accepted.addLast(now)
    return SpeakResult.QUEUED
  }

  /** Silence the current one and forget the rest. True when there was anything to stop. */
  fun stop(): Boolean {
    val had = speaking || waiting.isNotEmpty()
    waiting.clear()
    if (speaking) {
      finish("stopped")
      release()
    }
    return had
  }

  private fun start(item: Item): Boolean {
    if (hold == null) hold = port.hold() ?: return false
    val mine = ++turn
    stopCurrent = {} // until the engine has the words; done() may also arrive before speak() returns
    // A chime that plays first is held back by the ping too, so its time counts from there.
    afterPing(mine) {
      port.later(maxSpeechMs) { if (turn == mine && speaking) { trust.timedOut(port.now()); finish("timed_out"); next() } }
      if (item.delayMs > 0) port.later(item.delayMs) { afterPing(mine) { say(item, mine) } } else say(item, mine)
    }
    return true
  }

  private fun afterPing(mine: Long, block: () -> Unit) {
    if (turn != mine || !speaking) return
    val left = port.pingLeftMs()
    if (left > 0L) port.later(left) { afterPing(mine, block) } else block()
  }

  private fun say(item: Item, mine: Long) {
    val stop = port.speak(item.text, item.volume) { ok -> if (turn == mine && speaking) ended(ok) }
    if (turn == mine && speaking) stopCurrent = stop
  }

  private fun ended(ok: Boolean) {
    stopCurrent = null
    if (ok) trust.spoke()
    lastEnd = if (ok) "spoken" else "failed"
    next()
  }

  private fun finish(end: String) {
    val stop = stopCurrent
    stopCurrent = null
    turn++
    lastEnd = end
    stop?.invoke()
  }

  private fun next() {
    while (true) {
      val item = waiting.removeFirstOrNull() ?: break
      if (port.now() - item.at > MAX_AGE_MS || trust.paused(port.now()) || port.refusal() != null) continue
      if (start(item)) return
    }
    // The room still rings for a moment; "Hey Jarvis" must not hear our last word.
    val mine = turn
    port.later(TAIL_MS) { if (turn == mine && !speaking) release() }
  }

  private fun release() {
    hold?.let { runCatching { it.close() } }
    hold = null
  }

  companion object {
    const val MAX_WAITING = 3
    const val MAX_AGE_MS = 60_000L
    const val MAX_PER_WINDOW = 6
    const val RATE_WINDOW_MS = 60_000L
    /** An engine that never reports back must not hold the sound and the wake word for ever. */
    const val MAX_SPEECH_MS = 45_000L
    const val TAIL_MS = 400L
  }
}

/**
 * Every announcement that never reports back pauses "Hey Jarvis" until its time limit. After
 * [MAX_TIMEOUTS] in a row nothing is tried for [PAUSE_MS]; then one more timeout pauses again, and one
 * announcement spoken to the end clears it. Shared by every queue of the process; any thread.
 */
internal class EngineTrust {
  private var timeouts = 0
  private var pausedUntil: Long? = null

  @Synchronized fun timedOut(nowMs: Long) {
    if (++timeouts >= MAX_TIMEOUTS) pausedUntil = nowMs + PAUSE_MS
  }

  @Synchronized fun spoke() {
    timeouts = 0
    pausedUntil = null
  }

  @Synchronized fun paused(nowMs: Long): Boolean = pausedUntil?.let { nowMs < it } == true

  companion object {
    const val MAX_TIMEOUTS = 2
    const val PAUSE_MS = 10 * 60_000L
  }
}

/** Everything that forbids speaking, as one snapshot. Pure; the order is which reason is reported. */
internal data class SpeechFacts(
    val quietHours: Boolean,
    val doNotDisturb: Boolean,
    val callActive: Boolean,
    /** Another Hearthpane feature holds the microphone (intercom, voice memo). */
    val micClaimed: Boolean,
    /** A heard "Hey Jarvis" is opening Jarvis, another app is recording, or Jarvis is in front. */
    val jarvisBusy: Boolean,
    val streamVolume: Int,
) {
  fun refusal(): SpeakResult? = when {
    callActive -> SpeakResult.IN_CALL
    quietHours -> SpeakResult.QUIET_HOURS
    doNotDisturb -> SpeakResult.DO_NOT_DISTURB
    micClaimed -> SpeakResult.MIC_BUSY
    jarvisBusy -> SpeakResult.JARVIS_BUSY
    streamVolume <= 0 -> SpeakResult.VOLUME_OFF
    else -> null
  }
}
