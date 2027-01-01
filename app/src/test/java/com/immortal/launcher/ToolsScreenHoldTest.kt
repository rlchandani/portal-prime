/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When Tools keeps the photo frame away from a story or a voice memo. */
class ToolsScreenHoldTest {
    private val minute = 60_000L

    private fun story(phase: ToolsNarrationPhase, active: Boolean = true, voiceMs: Long = 0, lookedMs: Long = 0) =
        ToolsScreenHold.story(active, phase, voiceMs, lookedMs)

    private fun memo(recording: Boolean = false, playing: Boolean = false, active: Boolean = true, voiceMs: Long = 0) =
        ToolsScreenHold.memo(active, recording, playing, voiceMs)

    @Test fun aStoryReadAloudHoldsToItsEndHoweverLongAgoThePageWasTouched() {
        assertTrue(story(ToolsNarrationPhase.STARTING, lookedMs = 60 * minute))
        assertTrue(story(ToolsNarrationPhase.SPEAKING, voiceMs = 10 * minute, lookedMs = 60 * minute))
        assertFalse(story(ToolsNarrationPhase.IDLE, lookedMs = 60 * minute))
    }

    @Test fun aStoryOnlyLookedAtHoldsForFiveMinutes() {
        assertEquals(5 * minute, ToolsScreenHold.LOOKING_MS)
        assertTrue(story(ToolsNarrationPhase.IDLE, lookedMs = 5 * minute - 1))
        assertFalse(story(ToolsNarrationPhase.IDLE, lookedMs = 5 * minute))
    }

    @Test fun onlyAHandStartsTheFiveMinutesAgain() {
        assertTrue(ToolsScreenHold.scrolledByHand(scrolling = true, byItself = false))
        assertFalse(ToolsScreenHold.scrolledByHand(scrolling = true, byItself = true))
        assertFalse(ToolsScreenHold.scrolledByHand(scrolling = false, byItself = false))
    }

    @Test fun recordingAndPlayingHoldAndAnIdleMemoDoesNot() {
        assertTrue(memo(recording = true))
        assertTrue(memo(playing = true))
        assertFalse(memo())
    }

    @Test fun aHiddenPageNeverHolds() {
        ToolsNarrationPhase.entries.forEach { assertFalse(story(it, active = false)) }
        assertFalse(memo(recording = true, playing = true, active = false))
    }

    @Test fun aVoiceThatNeverEndsAndAForgottenRecordingLetGo() {
        val limit = ToolsScreenHold.VOICE_MS
        assertTrue(memo(recording = true, voiceMs = limit - 1))
        assertFalse(memo(recording = true, voiceMs = limit))
        assertFalse(story(ToolsNarrationPhase.SPEAKING, voiceMs = limit, lookedMs = limit))
        assertTrue("playback ends by itself", memo(playing = true, voiceMs = limit))
    }

    @Test fun listeningToARoomThatSaidAllowHoldsLikeTheOlderWays() {
        val room = IntercomAskBook.Peer("den-id", "Den", "host")
        val asking = IntercomAskBook.start(room, "a1b2c3d4e5f60718", 0L)
        val connecting = IntercomAskBook.Status.Connecting(room, "a1b2c3d4e5f60718")
        val listening = IntercomAskBook.Status.Listening(room, "a1b2c3d4e5f60718", 0L)
        assertTrue("the question isn't withdrawn", ToolsScreenHold.intercom(true, IntercomMode.IDLE, asking))
        assertTrue(ToolsScreenHold.intercom(true, IntercomMode.IDLE, listening))
        assertTrue(ToolsScreenHold.intercom(true, IntercomMode.IDLE, connecting))
        assertTrue(ToolsScreenHold.intercom(true, IntercomMode.LISTENING, IntercomAskBook.Status.Idle))
        assertTrue(ToolsScreenHold.intercom(true, IntercomMode.BROADCAST, IntercomAskBook.Status.Idle))
        for (ended in listOf(IntercomAskBook.Status.Idle, IntercomAskBook.Status.Ended(room, "")))
            assertFalse("$ended", ToolsScreenHold.intercom(true, IntercomMode.IDLE, ended))
        for (hidden in listOf(asking, listening))
            assertFalse("a hidden page", ToolsScreenHold.intercom(false, IntercomMode.IDLE, hidden))
    }

    /** No Compose on the JVM: that both pages ask is read from the source; the emulator check covers the rest. */
    @Test fun bothPagesAsk() {
        val source = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
            .first { it.exists() }.resolve("ApprovedToolsAudio.kt").readText()
        fun body(name: String) = source.substringAfter("fun $name(").substringBefore("\n}\n")
        assertTrue("ToolsMemoScreenHold(" in body("ToolsNotesContent"))
        assertTrue("ToolsStoryScreenHold(narrator, scroll, places)" in body("ToolsStoryReader"))
        assertEquals(2, Regex("""\)\) KeepInteractiveScreenAwake\(\)""").findAll(source).count())
        assertTrue("ToolsScreenHold.intercom(pageActive, mode, ask)) IntercomNightScreen()" in body("ToolsIntercomContent"))
        assertTrue("DisposableEffect(pageActive)" in body("ToolsIntercomContent"))
        assertTrue("IntercomAsk.leave(context)" in body("ToolsIntercomContent").substringAfter("IntercomAsk.pages.gone("))
    }
}
