/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.capture

import com.immortal.launcher.jarvis.wake.SpeakerEnroll

/** Who is teaching Jarvis their voice: a stable profile [id] and the [name] shown in Settings. */
internal data class VoiceSpeaker(val id: String, val name: String) {
  companion object {
    /** The profile id of a Who's there? person (one profile per person, re-teaching replaces it). */
    fun ofPerson(personId: String, name: String) = VoiceSpeaker("who:$personId", name)
  }
}

/**
 * Whose voice can be taught from this screen: [me] (the person Who's there? recognises in front, if any) first, then
 * the rest of the household. With nobody set up in Who's there? there is a single unnamed owner profile.
 */
internal data class VoiceChoices(val me: VoiceSpeaker?, val all: List<VoiceSpeaker>) {
  companion object {
    const val OWNER_ID = "owner"

    /** From the recognised person's id ([meId], null if none) and the household's (id, name) list. */
    fun of(meId: String?, household: List<Pair<String, String>>): VoiceChoices {
      val people = household.distinctBy { it.first }.map { VoiceSpeaker.ofPerson(it.first, it.second) }
      val me = meId?.let { id -> people.firstOrNull { it.id == VoiceSpeaker.ofPerson(id, "").id } }
      if (people.isEmpty()) return VoiceSpeaker(OWNER_ID, "").let { VoiceChoices(it, listOf(it)) }
      return VoiceChoices(me, listOfNotNull(me) + people.filter { it != me })
    }
  }
}

/** Where a Siri-style "Hey Jarvis" ×5 enrollment is. */
internal enum class EnrollPhase { HOME, LISTENING, CHECKING, RETRY, SAVING, DONE, FAILED }

/** Why a take was refused, in words the person can act on. */
internal enum class RetryReason(val title: String, val hint: String) {
  NOT_HEARD("Didn't catch that", "Say “Hey Jarvis” clearly, in your normal voice."),
  SILENT("I couldn't hear you", "Come a little closer and say “Hey Jarvis” while the mic is listening."),
  MIC("The microphone is busy", "Try again in a moment."),
}

/**
 * The immutable progress of one enrollment: five accepted takes ([SpeakerEnroll.TAKES]) for [speaker], each kept only
 * as its 1.5 s window in memory until the profile is built (audio never reaches storage). Every transition returns a
 * new value; the controller feeds it judged takes and the screen renders [prompt] / [progress].
 */
internal data class VoiceEnrollState(
    val phase: EnrollPhase = EnrollPhase.HOME,
    val speaker: VoiceSpeaker? = null,
    val windows: List<FloatArray> = emptyList(),
    val retry: RetryReason? = null,
) {
  val total: Int get() = SpeakerEnroll.TAKES

  /** The take being asked for, 1-based (stays at [total] once all are in). */
  val take: Int get() = minOf(windows.size + 1, total)

  /** Accepted takes so far. */
  val progress: Int get() = windows.size

  /** "Say “Hey Jarvis” — 1 of 5". */
  val prompt: String get() = "Say “Hey Jarvis” — $take of $total"

  fun start(who: VoiceSpeaker) = VoiceEnrollState(EnrollPhase.LISTENING, who)

  /** A take finished recording and is being judged. */
  fun checking() = if (phase == EnrollPhase.LISTENING) copy(phase = EnrollPhase.CHECKING) else this

  /** The judged take: accepted ones advance (the fifth starts saving); refusals ask again. */
  fun judged(result: SpeakerEnroll.Take): VoiceEnrollState {
    if (phase != EnrollPhase.CHECKING) return this
    return when (result) {
      is SpeakerEnroll.Take.Accepted -> {
        val next = windows + result.window
        copy(phase = if (next.size >= total) EnrollPhase.SAVING else EnrollPhase.LISTENING, windows = next, retry = null)
      }
      is SpeakerEnroll.Take.NotHeard -> copy(phase = EnrollPhase.RETRY, retry = RetryReason.NOT_HEARD)
      SpeakerEnroll.Take.Silent, SpeakerEnroll.Take.TooShort -> copy(phase = EnrollPhase.RETRY, retry = RetryReason.SILENT)
    }
  }

  /** The take could not be recorded at all. */
  fun micFailed() = copy(phase = EnrollPhase.RETRY, retry = RetryReason.MIC)

  /** Ask for the same take again. */
  fun again() = if (phase == EnrollPhase.RETRY) copy(phase = EnrollPhase.LISTENING, retry = null) else this

  /** The profile was saved (or not). The windows are dropped either way. */
  fun saved(ok: Boolean) = copy(phase = if (ok) EnrollPhase.DONE else EnrollPhase.FAILED, windows = emptyList())

  /** Leave the flow; anything recorded is discarded. */
  fun cancel() = VoiceEnrollState()

  /** Takes are being recorded, or the next one waits; "Hey Jarvis" stands aside all that time. */
  val holdsMic: Boolean get() = phase == EnrollPhase.LISTENING || phase == EnrollPhase.CHECKING || phase == EnrollPhase.RETRY
}
