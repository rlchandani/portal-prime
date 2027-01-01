/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.*

/** Executes the compiled Notes local stop function, without composing a screen or native audio. */
class ToolsMemoStopCallbackTest {
    private class State {
        val recording = mutableStateOf(true)
        val starting = mutableStateOf(false)
        val stopping = mutableStateOf(false)
        val message = mutableStateOf<String?>(null)
        val deleting = mutableStateOf(false)
        val playing = mutableStateOf(false)
        val preparing = mutableStateOf(false)
        val endedByScreen = mutableStateOf(false)
        val hasMemo = mutableStateOf(false)
        val savedMemo = mutableStateOf<MemoOnHome.Saved?>(null)
        val loading = mutableStateOf(false)
        val clearText = mutableStateOf(false)
        val discardText = mutableStateOf(false)
        val deleteMemo = mutableStateOf(false)

        fun stop(audio: AudioNote, context: Context) {
            val method = Class.forName("com.immortal.launcher.ApprovedToolsAudioKt")
                .declaredMethods.single { it.name == "ToolsNotesContent\$stopAudio" }
            method.isAccessible = true
            // What the function captures: the page's states in the order it first uses them. Where the compiler puts
            // the recorder and the context between them depends on how they are used, so those two go by type.
            val states = ArrayDeque<MutableState<*>>(listOf(recording, starting, stopping, message, deleting, playing,
                preparing, endedByScreen, hasMemo, savedMemo, loading, clearText, discardText, deleteMemo))
            val arguments = method.parameterTypes.map { type ->
                when (type) {
                    AudioNote::class.java -> audio
                    Context::class.java -> context
                    else -> states.removeFirst()
                }
            }
            assertTrue("stopAudio no longer uses ${states.size} of these states", states.isEmpty())
            method.invoke(null, *arguments.toTypedArray())
        }
    }

    private val context = PrefsPortal().context

    private fun fixture(saved: Boolean = true, action: (State, () -> Unit, MutableList<(Boolean) -> Unit>) -> Unit) {
        val dir = Files.createTempDirectory("immortal-memo-ui-test-").toFile()
        `when`(context.filesDir).thenReturn(dir)
        if (saved) NotesConfig.audioFile(context).writeText("previous memo")
        val audio = mock(AudioNote::class.java)
        val callbacks = mutableListOf<(Boolean) -> Unit>()
        doAnswer { invocation ->
            callbacks.add(invocation.getArgument(0))
            null
        }.`when`(audio).stopAsync(any<(Boolean) -> Unit>() ?: {})
        val state = State()
        try {
            action(state, { state.stop(audio, context) }, callbacks)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun repeatedStopRetainsFirstOutcomeAndPreviousMemoControls() = fixture { state, stop, callbacks ->
        stop()
        stop()
        assertEquals(1, callbacks.size)
        assertTrue(state.stopping.value)
        callbacks.single()(false)
        assertFalse(state.stopping.value)
        assertTrue(state.hasMemo.value)
        assertEquals("The new recording couldn't be saved. Your previous memo is still available.", state.message.value)
    }

    @Test fun successfulRecordingReportsSaved() = fixture { state, stop, callbacks ->
        stop()
        callbacks.single()(true)
        assertFalse(state.stopping.value)
        assertTrue(state.hasMemo.value)
        assertEquals("Voice memo saved.", state.message.value)
    }

    @Test fun thePageStoppingAfterTheScreenOffKeepsTheOutcome() = fixture { state, stop, callbacks ->
        stop() // the screen went off
        state.endedByScreen.value = true
        callbacks.single()(true)
        stop() // Android stops the page a moment later
        assertEquals("Voice memo saved.", state.message.value)
        stop() // the next time the page is left the line goes, as before
        assertEquals(null, state.message.value)
    }

    @Test fun failedFirstRecordingKeepsRetryMessage() = fixture(saved = false) { state, stop, callbacks ->
        stop()
        callbacks.single()(false)
        assertFalse(state.hasMemo.value)
        assertEquals("The recording was too short or couldn't be saved. Try recording again.", state.message.value)
    }

    @Test fun deletionOwnsItsStateWhileStopSettles() = fixture { state, stop, callbacks ->
        stop()
        state.deleting.value = true
        state.message.value = "Deleting voice memo…"
        callbacks.single()(false)
        assertEquals("Deleting voice memo…", state.message.value)
        assertFalse(state.hasMemo.value)
    }

    /** Stops with "A voice memo is waiting" on; [left] is what the recorder leaves behind before Home asks. */
    private fun linesOnHomeAfter(state: State, stop: () -> Unit, left: () -> Unit): List<String> {
        NoteOnHomeConfig.setMemoEnabled(context, true)
        state.savedMemo.value = MemoOnHome.saved(context)
        reloadHome()
        try {
            val questions = mutableListOf<(Boolean) -> Unit>()
            mockConstruction(AudioNote::class.java) { own, _ ->
                doAnswer { invocation ->
                    questions.add(invocation.getArgument(0))
                    null
                }.`when`(own).hasMemoAsync(any<(Boolean) -> Unit>() ?: {})
            }.use { stop() }
            left()
            questions.forEach { it(true) }
            return HomeNoteStore.current(context).active.map { it.summary }
        } finally {
            reloadHome()
        }
    }

    private fun reloadHome() =
        HomeNoteStore::class.java.getDeclaredField("loaded").apply { isAccessible = true }.setBoolean(null, false)

    @Test fun aNewRecordingIsAnnouncedOnHome() = fixture { state, stop, _ ->
        val lines = linesOnHomeAfter(state, stop) { NotesConfig.audioFile(context).writeText("a new and longer memo") }
        assertEquals(listOf("A voice memo is waiting"), lines)
    }

    @Test fun theMemoFromBeforeTheRecordingIsNotAnnouncedAgain() = fixture { state, stop, _ ->
        assertEquals(emptyList<String>(), linesOnHomeAfter(state, stop) {})
    }

    @Test fun stoppingPlaybackAnnouncesNothing() = fixture { state, stop, _ ->
        state.recording.value = false
        state.playing.value = true
        val lines = linesOnHomeAfter(state, stop) { NotesConfig.audioFile(context).writeText("a new and longer memo") }
        assertEquals(emptyList<String>(), lines)
    }
}
