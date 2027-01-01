/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.Manifest
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.immortal.launcher.ui.theme.LocalApprovedPalette
import kotlinx.coroutines.delay
import androidx.compose.runtime.collectAsState

/** One saved text note and one memo, with a draft retained by the host's SaveableStateHolder. */
@Composable
internal fun ToolsNotesContent() {
    val context = LocalContext.current
    val pageActive = LocalApprovedLauncherPageActive.current
    val audio = remember(context) { AudioNote(context.applicationContext) }
    // One read of the saved note for both states (it was read twice inside the composition).
    val stored = remember(context) { NotesConfig.loadText(context) }
    var text by rememberSaveable { mutableStateOf(stored) }
    var savedText by remember { mutableStateOf(stored) }
    var savedNotice by rememberSaveable { mutableStateOf(false) }
    var hasMemo by remember { mutableStateOf(false) }
    var savedMemo by remember { mutableStateOf<MemoOnHome.Saved?>(null) }
    var memoLoading by remember { mutableStateOf(true) }
    var recording by remember { mutableStateOf(false) }
    var recorderStarting by remember { mutableStateOf(false) }
    var recorderStopping by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var playbackPreparing by remember { mutableStateOf(false) }
    var memoDeleting by remember { mutableStateOf(false) }
    var micGranted by remember { mutableStateOf(toolsMicrophoneGranted(context)) }
    var permissionRequest by remember { mutableStateOf<Long?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    // The page may stop right after the screen-off that ended the recording: what became of the memo is still said.
    var endedByScreen by remember { mutableStateOf(false) }
    var clearText by remember { mutableStateOf(false) }
    var discardText by remember { mutableStateOf(false) }
    var deleteMemo by remember { mutableStateOf(false) }

    fun stopAudio() {
        // Keep an outstanding Android permission request until its result arrives.
        // Otherwise an old result could be mistaken for a new request after re-entry.
        val wasRecording = recording || recorderStarting || recorderStopping || audio.isRecording
        // Repeated hide/stop events must keep the first finalization outcome.
        if (recorderStopping) return
        recorderStopping = wasRecording
        if (wasRecording) message = "Saving voice memo…"
        else if (!memoDeleting) message = when {
            playing || playbackPreparing -> "Playback stopped."
            endedByScreen -> message
            else -> null
        }
        endedByScreen = false
        audio.stopAsync { saved ->
            if (!memoDeleting) {
                hasMemo = NotesConfig.hasAudioNote(context)
                recorderStopping = false
                if (wasRecording) {
                    message = if (saved) "Voice memo saved."
                        else if (hasMemo) "The new recording couldn't be saved. Your previous memo is still available."
                        else "The recording was too short or couldn't be saved. Try recording again."
                }
            }
        }
        if (wasRecording) MemoOnHome.afterAudioWork(context.applicationContext, savedMemo)
        recording = false
        recorderStarting = false
        playing = false
        playbackPreparing = false
        memoLoading = false
        clearText = false
        discardText = false
        deleteMemo = false
    }
    val policy = rememberToolsAudioSessionPolicy { stopAudio() }
    fun recordsOrWillRecord() = recording || recorderStarting || permissionRequest != null
    MicEndsUnseen(recordsOrWillRecord()) {
        if (recordsOrWillRecord()) {
            policy.invalidate()
            stopAudio()
            endedByScreen = true
        }
    }
    DisposableEffect(audio) {
        onDispose { audio.release() }
    }
    LaunchedEffect(pageActive) {
        if (pageActive) {
            micGranted = toolsMicrophoneGranted(context)
            if (!recording && !recorderStarting && !recorderStopping && !memoDeleting &&
                !playing && !playbackPreparing) {
                memoLoading = true
                audio.hasMemoAsync { exists ->
                    hasMemo = exists
                    memoLoading = false
                }
            }
        }
    }

    fun beginRecording() {
        val request = policy.begin() ?: return
        // Starting audio supersedes any pending memo snapshot and its callback.
        memoLoading = false
        playing = false
        playbackPreparing = false
        recorderStarting = true
        savedMemo = MemoOnHome.saved(context)
        message = "Starting recording…"
        audio.startRecordingAsync { started ->
            if (policy.accepts(request)) {
                recorderStarting = false
                recording = started
                hasMemo = NotesConfig.hasAudioNote(context)
                message = if (started) null
                    else "The microphone couldn't start. Check microphone access and try again."
            }
        }
    }
    val permission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val request = permissionRequest
        permissionRequest = null
        if (request != null && policy.accepts(request)) {
            micGranted = granted
            if (granted) beginRecording()
            else message = "Microphone access is needed to record a voice memo."
        }
    }
    fun requestRecording() {
        policy.begin() ?: return
        micGranted = toolsMicrophoneGranted(context)
        if (micGranted) beginRecording()
        else {
            policy.invalidate()
            audio.stopPlaying()
            playing = false
            playbackPreparing = false
            permissionRequest = policy.begin() ?: return
            message = "Allow microphone access to record a voice memo."
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    fun togglePlayback() {
        if (playing || playbackPreparing) {
            policy.invalidate()
            audio.stopPlaying()
            playing = false
            playbackPreparing = false
            message = "Playback stopped."
            return
        }
        val request = policy.begin() ?: return
        playbackPreparing = true
        message = "Preparing playback…"
        audio.playAsync(
            onStarted = {
                if (policy.accepts(request)) {
                    playbackPreparing = false
                    playing = true
                    message = null
                }
            },
            onDone = {
                if (policy.accepts(request)) {
                    playbackPreparing = false
                    playing = false
                    message = "Playback ended."
                }
            },
            onError = {
                if (policy.accepts(request)) {
                    playbackPreparing = false
                    playing = false
                    message = "The voice memo couldn't play. Try recording it again."
                }
            },
        )
    }

    ToolsMemoScreenHold(recording = recorderStarting || recording, playing = playbackPreparing || playing)

    ToolsTwoPane(
        fill = true,
        left = {
            ToolsPanel("Your message", toolsFillWeight(), fill = true) {
                ToolsField("Note", text, {
                    text = it
                    savedNotice = false
                }, modifier = toolsFillWeight().fillMaxWidth().heightIn(min = 280.dp), multiline = true,
                    placeholder = "Write something for whoever comes next…",
                    fillHeight = LocalToolsPaneFills.current)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    ToolsButton("Save note", primary = true, modifier = Modifier.weight(1f)) {
                        NotesConfig.saveText(context, text)
                        NoteOnHome.saved(context, text)
                        savedText = text
                        savedNotice = true
                    }
                    ToolsButton("Clear note", destructive = true,
                        enabled = text.isNotEmpty() || savedText.isNotEmpty(),
                        modifier = Modifier.weight(1f)) { clearText = true }
                }
                if (text != savedText) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        ToolsStatus("Unsaved changes")
                        ToolsButton("Discard changes") { discardText = true }
                    }
                }
                else if (savedNotice) ToolsStatus("Saved", active = true)
            }
        },
        right = {
            ToolsPanel("Voice memo", toolsFillWeight(), fill = true) {
                val p = LocalApprovedPalette.current
                val memoTitle = when {
                    memoDeleting -> "Deleting voice memo…"
                    recorderStopping -> "Saving your voice memo…"
                    recorderStarting -> "Starting recording…"
                    recording -> "Recording your memo…"
                    playbackPreparing -> "Preparing your voice memo…"
                    playing -> "Playing your voice memo"
                    memoLoading -> "Checking your voice memo…"
                    hasMemo -> "A voice memo is waiting"
                    else -> "No memo yet"
                }
                Column(
                    toolsFillWeight().fillMaxWidth().heightIn(min = 320.dp)
                        .clip(RoundedCornerShape(20.dp)).background(p.surface2).padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                ) {
                    Box(Modifier.size(108.dp).clip(CircleShape)
                        .background(if (recording) NOTES_RECORD_RED.copy(alpha = .22f) else p.surface),
                        contentAlignment = Alignment.Center) {
                        ApprovedIcon("mic", Modifier.size(48.dp), if (recording) NOTES_RECORD_RED else p.accent)
                    }
                    Text(memoTitle, color = p.text, fontSize = 28.sp, lineHeight = 36.sp,
                        fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
                    if (!hasMemo && !recording && !recorderStarting && !recorderStopping)
                        Text("Some things are easier to say.", color = p.secondary, fontSize = 22.sp,
                            lineHeight = 30.sp, textAlign = TextAlign.Center)
                }
                message?.let { ToolsStatus(it, active = recording || playing) }
                ToolsButton(
                    when {
                        memoDeleting -> "Deleting memo…"
                        recorderStopping -> "Saving memo…"
                        recording || recorderStarting -> "Stop recording"
                        memoLoading -> "Checking memo…"
                        permissionRequest != null -> "Waiting for microphone access…"
                        !micGranted -> "Allow microphone"
                        hasMemo -> "Re-record memo"
                        else -> "Record a memo"
                    },
                    primary = true,
                    leadingDot = NOTES_RECORD_RED.takeIf {
                        micGranted && permissionRequest == null && !recording && !recorderStarting &&
                            !recorderStopping && !memoLoading && !memoDeleting
                    },
                    enabled = permissionRequest == null && !recorderStopping &&
                        !memoDeleting && (!memoLoading || recording || recorderStarting),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (recording || recorderStarting) {
                        policy.invalidate()
                        stopAudio()
                    } else requestRecording()
                }
                if (hasMemo && !recording && !recorderStarting) {
                    ToolsButton(if (playing || playbackPreparing) "Stop playback" else "Play memo",
                        enabled = !recorderStopping && !memoDeleting && !memoLoading,
                        modifier = Modifier.fillMaxWidth(), onClick = ::togglePlayback)
                    ToolsButton("Delete memo", destructive = true,
                        enabled = !recorderStopping && !memoDeleting && !memoLoading,
                        modifier = Modifier.fillMaxWidth()) { deleteMemo = true }
                    ToolsText("Your previous memo stays until the new recording is saved.", secondary = true)
                }
                if (!micGranted) {
                    ToolsText("Allow microphone access before recording. Speak close to this Portal.",
                        secondary = true)
                }
            }
        },
    )
    if (discardText && pageActive) {
        ToolsConfirm("Discard changes?",
            "Your unsaved edits will be discarded. The saved note will stay unchanged.",
            "Discard changes", { discardText = false }) {
            text = savedText
            savedNotice = false
            discardText = false
        }
    }
    if (clearText && pageActive) {
        ToolsConfirm("Clear this note?", "Clear the saved note and the message in this editor?",
            "Clear note", { clearText = false }) {
            NotesConfig.clearText(context)
            NoteOnHome.saved(context, "")
            text = ""
            savedText = ""
            savedNotice = true
            clearText = false
        }
    }
    if (deleteMemo && pageActive) {
        ToolsConfirm("Delete voice memo?", "The saved voice memo will be removed.", "Delete memo",
            { deleteMemo = false }) {
            policy.invalidate()
            recording = false
            recorderStarting = false
            playing = false
            playbackPreparing = false
            memoDeleting = true
            deleteMemo = false
            message = "Deleting voice memo…"
            val before = MemoOnHome.saved(context)
            audio.deleteMemoAsync { deleted ->
                memoDeleting = false
                recorderStopping = false
                hasMemo = !deleted
                message = if (deleted) "Voice memo deleted."
                    else "The voice memo couldn't be deleted. Try again."
            }
            MemoOnHome.afterAudioWork(context.applicationContext, before)
        }
    }
}

internal enum class IntercomMode { IDLE, STARTING_BROADCAST, BROADCAST, CONNECTING, LISTENING }

private const val INTERCOM_LISTEN_IDLE = "Same-network connection"

/** The record dot: the universal "recording" red. */
private val NOTES_RECORD_RED = Color(0xFFE5484D)

/** Presence ages out after 90 s without a hello; re-check it this often while Intercom is open. */
private const val ROOM_PRESENCE_TICK_MS = 15_000L

/** Continuous one-way LAN audio; LanAudio owns all sockets/mics through LanAudioSessions. */
@Composable
internal fun ToolsIntercomContent() {
    val context = LocalContext.current
    val pageActive = LocalApprovedLauncherPageActive.current
    val lan = remember { LanAudio() }
    val handler = remember { Handler(Looper.getMainLooper()) }
    var host by rememberSaveable { mutableStateOf("") }
    var typingAddress by rememberSaveable { mutableStateOf(false) }
    val ask by IntercomAsk.asking.collectAsState()
    val askLink by IntercomAsk.link.collectAsState()
    var askNow by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(ask, pageActive) {
        // The countdown and the listening time tick only while there is something to count.
        while (pageActive && IntercomAskBook.sid(ask) != null) { askNow = System.currentTimeMillis(); delay(250) }
    }
    // Like the rest of this tool, leaving it ends what it started: a request or, with its reason, a listening session.
    // Another tool takes this pane out of the composition at once, so the page is counted and not watched.
    DisposableEffect(pageActive) {
        if (pageActive) IntercomAsk.pages.shown()
        onDispose {
            if (pageActive) IntercomAsk.pages.gone((context as? android.app.Activity)?.isChangingConfigurations == true) {
                IntercomAsk.leave(context)
            }
        }
    }
    var listeningTo by remember { mutableStateOf<String?>(null) }
    val peers by CallingStore.peers.collectAsState()
    var nowMs by remember { mutableStateOf(Calling.now()) }
    val rooms = remember(peers, nowMs) { ToolsIntercomRooms.rooms(peers, nowMs) }
    val selfName = remember { runCatching { Calling.selfName(context) }.getOrDefault("") }
    var mode by remember { mutableStateOf(IntercomMode.IDLE) }
    var broadcastStatus by remember { mutableStateOf("Microphone idle") }
    var listenStatus by remember { mutableStateOf(INTERCOM_LISTEN_IDLE) }
    var micGranted by remember { mutableStateOf(toolsMicrophoneGranted(context)) }
    var permissionRequest by remember { mutableStateOf<Long?>(null) }
    var runningRequest by remember { mutableStateOf<Long?>(null) }
    // The Wi-Fi address is a binder call: read it off the main thread when the pane becomes active
    // (it was read during composition and again right after).
    var myIp by remember { mutableStateOf("") }

    // Listening ended by itself: the button offers to start it again.
    var listenAgain by remember { mutableStateOf(false) }
    fun stop(onPurpose: Boolean = true) {
        runningRequest = null
        listeningTo = null
        listenAgain = false
        lan.stop(onPurpose)
        mode = IntercomMode.IDLE
        broadcastStatus = "Microphone idle"
        listenStatus = INTERCOM_LISTEN_IDLE
    }
    fun interrupted() {
        val was = mode
        // Leaving reports more than once; the later ones must not wipe the reason.
        val saidListening = listenStatus.takeIf { it == IntercomNight.LISTENING_STOPPED }
        val saidBroadcast = broadcastStatus.takeIf { it == IntercomNight.BROADCAST_STOPPED }
        stop(onPurpose = false)
        saidListening?.let { listenStatus = it }
        saidBroadcast?.let { broadcastStatus = it }
        IntercomNight.interrupted(was)?.let {
            if (was == IntercomMode.LISTENING || was == IntercomMode.CONNECTING) listenStatus = it else broadcastStatus = it
        }
        if (was == IntercomMode.LISTENING && !PersonHere.left()) IntercomAsk.endSound.ring(context.applicationContext)
    }
    val policy = rememberToolsAudioSessionPolicy { interrupted() }
    DisposableEffect(pageActive, policy) {
        val page = Any()
        if (pageActive) IntercomFrame.watch(page) {
            IntercomAsk.leave(context)
            policy.invalidate()
            interrupted()
        }
        onDispose { IntercomFrame.unwatch(page) }
    }
    MicEndsUnseen(mode == IntercomMode.BROADCAST || mode == IntercomMode.STARTING_BROADCAST || permissionRequest != null) {
        policy.invalidate()
        interrupted()
    }
    LaunchedEffect(pageActive, permissionRequest) {
        if (pageActive) {
            micGranted = toolsMicrophoneGranted(context)
            myIp = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { toolsLocalIp(context) }
        }
    }
    // Presence ages out without a new hello; re-evaluate it while the pane is in front.
    // Like the Calls screens: ask the house for fresh hellos on arrival (rate-limited by Calling),
    // so a room that is on never shows Offline just because its last hello aged past 90 s.
    LaunchedEffect(pageActive) {
        if (pageActive) Calling.refreshPresence(context)
        while (pageActive) { nowMs = Calling.now(); delay(ROOM_PRESENCE_TICK_MS) }
    }
    fun householdOrExplain(onMissing: (String) -> Unit): IntercomCredentials? =
        IntercomCredentials.load(context).also { if (it == null) onMissing(IntercomCredentials.SETUP_MESSAGE) }
    fun beginBroadcast() {
        val credentials = householdOrExplain { broadcastStatus = it } ?: return
        val request = policy.begin() ?: return
        stop()
        runningRequest = request
        mode = IntercomMode.STARTING_BROADCAST
        broadcastStatus = "Opening broadcast…"
        lan.startBroadcast(credentials) { started ->
            handler.post {
                if (policy.accepts(request)) {
                    if (started && lan.isActive) {
                        mode = IntercomMode.BROADCAST
                        // A bound socket is ready for listeners; it does not verify mic delivery.
                        broadcastStatus = "Broadcast open · ready for listeners"
                    } else {
                        mode = IntercomMode.IDLE
                        runningRequest = null
                        broadcastStatus = "Couldn't open the broadcast. Port ${lan.PORT} may be in use."
                    }
                }
            }
        }
    }
    val permission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val request = permissionRequest
        permissionRequest = null
        if (request != null && policy.accepts(request)) {
            micGranted = granted
            if (granted) beginBroadcast()
            else broadcastStatus = "Microphone access is needed to broadcast this room."
        }
    }
    fun requestBroadcast() {
        policy.begin() ?: return
        stop()
        if (householdOrExplain { broadcastStatus = it } == null) return
        micGranted = toolsMicrophoneGranted(context)
        if (micGranted) beginBroadcast()
        else {
            permissionRequest = policy.begin() ?: return
            broadcastStatus = "Allow microphone access to broadcast this room."
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    fun beginListening(address: String = host.trim(), roomId: String? = null, label: String = address) {
        if (address.isEmpty() || address.any(Char::isWhitespace) || '/' in address) {
            listenStatus = "Enter the other Portal's IP address or hostname."
            return
        }
        val credentials = householdOrExplain { listenStatus = it } ?: return
        val request = policy.begin() ?: return
        stop()
        runningRequest = request
        listeningTo = roomId
        mode = IntercomMode.CONNECTING
        listenStatus = "Connecting to $label…"
        lan.startListening(address, credentials, onLink = { link ->
            handler.post {
                if (policy.accepts(request)) {
                    listenStatus = if (link == LanLink.BACK) "${link.text} Listening to $label" else link.text
                    IntercomLinkAlert.told(context, link)
                }
            }
        }) { connected ->
            handler.post {
                if (policy.accepts(request)) {
                    if (connected && lan.isActive) {
                        mode = IntercomMode.LISTENING
                        listenStatus = "Listening to $label"
                    } else {
                        mode = IntercomMode.IDLE
                        runningRequest = null
                        listeningTo = null
                        listenStatus = "Couldn't connect to $label. Start broadcasting there first."
                    }
                }
            }
        }
    }

    if (ToolsScreenHold.intercom(pageActive, mode, ask)) IntercomNightScreen()

    // The engine has no terminal UI callback. Observe only a live foreground session,
    // so a later disconnect cannot leave "Connected" displayed indefinitely.
    LaunchedEffect(mode, runningRequest, pageActive) {
        val request = runningRequest ?: return@LaunchedEffect
        val wasBroadcast = mode == IntercomMode.BROADCAST
        if (!wasBroadcast && mode != IntercomMode.LISTENING) return@LaunchedEffect
        while (policy.accepts(request)) {
            delay(500)
            if (policy.accepts(request) && !lan.isActive) {
                policy.invalidate()
                val why = lan.ended?.text
                stop()
                listenAgain = !wasBroadcast
                if (wasBroadcast) broadcastStatus = why ?: "Broadcast ended. Start again when you're ready."
                else {
                    listenStatus = why ?: "Connection ended. Check the other Portal and try Listen again."
                    IntercomAsk.endSound.ring(context.applicationContext)
                }
                break
            }
        }
    }

    val broadcasting = mode == IntercomMode.BROADCAST
    val broadcastBusy = broadcasting || mode == IntercomMode.STARTING_BROADCAST ||
        permissionRequest != null
    val listening = mode == IntercomMode.LISTENING
    val listenBusy = listening || mode == IntercomMode.CONNECTING
    ToolsTwoPane(
        fill = true,
        left = {
            ToolsPanel("Broadcast this room", toolsFillWeight(), fill = true) {
                Column(
                    toolsFillWeight().fillMaxWidth().heightIn(min = 320.dp)
                        .padding(horizontal = 32.dp, vertical = 40.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
                ) {
                    ApprovedIcon("megaphone", Modifier.size(64.dp),
                        LocalApprovedPalette.current.accent)
                    ToolsText(if (broadcasting) "Broadcasting" else "Let the house hear you")
                    Text("Send this Portal's microphone to every Portal that's listening.",
                        color = LocalApprovedPalette.current.secondary,
                        fontSize = 22.sp, lineHeight = 33.sp, textAlign = TextAlign.Center)
                }
                ToolsButton(
                    when {
                        permissionRequest != null -> "Waiting for microphone access…"
                        broadcastBusy -> "Stop broadcasting"
                        !micGranted -> "Allow microphone"
                        else -> "Start broadcasting"
                    }, primary = true, enabled = permissionRequest == null,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (broadcastBusy) {
                        policy.invalidate()
                        stop()
                    } else requestBroadcast()
                }
                ToolsStatus(broadcastStatus, active = broadcasting)
            }
        },
        right = {
            ToolsPanel("Listen to another Portal", Modifier.weight(1f), fill = true) {
                ToolsText("Your household's Portals on this Wi-Fi.", secondary = true)
                if (rooms.isEmpty()) ToolsText("No other Portals heard yet. They appear here once they're on.", secondary = true)
                // Owner-approved 2026-12-04: Listen asks the room first (IntercomAsk); the row shows the request.
                val asked = IntercomAskBook.peer(ask)?.id
                rooms.forEach { room ->
                    if (asked == room.id && ask != IntercomAskBook.Status.Idle) {
                        IntercomAskRow(ask, room, askNow, askLink,
                            onCancel = { IntercomAsk.cancel(context) },
                            onAskAgain = { room.address?.let { IntercomAsk.ask(context, IntercomAskBook.Peer(room.id, room.name, it)) } })
                    } else {
                        IntercomRoomRow(room, active = false,
                            enabled = room.canListen && !listenBusy && IntercomAskBook.sid(ask) == null) {
                            room.address?.let { IntercomAsk.ask(context, IntercomAskBook.Peer(room.id, room.name, it)) }
                        }
                    }
                }
                IntercomAskBook.peer(ask)?.let { peer ->
                    IntercomAskNote(when (ask) {
                        is IntercomAskBook.Status.Asking ->
                            "${peer.name} sees who's asking and chooses. If no one answers in a minute, the request is cancelled."
                        is IntercomAskBook.Status.Listening ->
                            "${peer.name} shows \"${selfName.ifBlank { "This Portal" }} is listening\" the whole time and can stop it there."
                        else -> null
                    })
                }
                if (typingAddress) {
                    ToolsField("Other Portal's address", host, { host = it }, modifier = Modifier.fillMaxWidth())
                    val typedActive = listenBusy && listeningTo == null
                    ToolsButton(if (typedActive) "Stop listening" else if (listenAgain) "Listen again" else "Listen", primary = true,
                        enabled = !listenBusy || typedActive, modifier = Modifier.fillMaxWidth()) {
                        if (typedActive) { policy.invalidate(); stop() } else beginListening()
                    }
                }
                Spacer(toolsFillWeight())
                // The idle line says nothing the heading doesn't; show status once something happens.
                if (listenStatus != INTERCOM_LISTEN_IDLE) ToolsStatus(listenStatus, active = listening && listenStatus != LanLink.LOST.text)
                ToolsText(when {
                    myIp.isEmpty() -> "This Portal's address is unavailable. Check its Wi-Fi connection."
                    selfName.isNotBlank() -> "This Portal: $selfName · $myIp"
                    else -> "This Portal's address: $myIp"
                }, secondary = true)
                if (!typingAddress) ToolsLinkText("Enter an address instead") { typingAddress = true }
            }
        },
    )
}

/** The entire bundled library stays in this workspace; picking a story never starts speech. */
@Composable
internal fun ToolsStoriesContent() {
    var selected by rememberSaveable { mutableStateOf(-1) }
    val story = Stories.ALL.getOrNull(selected)
    if (story == null) {
        ToolsPanel("Pick a story", Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            ToolsText("Read together, or let the Portal read aloud. These stories work without internet.",
                secondary = true)
            Stories.ALL.forEachIndexed { index, entry ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 108.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ToolsText("${entry.emoji}  ${entry.title}")
                        ToolsText("Bundled short story", secondary = true)
                    }
                    // Five identical "Read" buttons: name the story for screen readers.
                    ToolsButton("Read", primary = true,
                        modifier = Modifier.semantics { contentDescription = "Read ${entry.title}" }) { selected = index }
                }
            }
        }
    } else {
        key(selected) { ToolsStoryReader(story, onBack = { selected = -1 }) }
    }
}

@Composable
private fun ToolsStoryReader(story: Stories.Story, onBack: () -> Unit) {
    val context = LocalContext.current
    val pageActive = LocalApprovedLauncherPageActive.current
    val narrator = remember(context) { ToolsStoryNarrator(context.applicationContext) }
    val policy = rememberToolsAudioSessionPolicy { narrator.stop() }
    DisposableEffect(narrator) {
        narrator.initialize()
        onDispose { narrator.release() }
    }
    fun backToLibrary() {
        policy.invalidate()
        narrator.stop()
        onBack()
    }
    BackHandler(enabled = pageActive, onBack = ::backToLibrary)
    val scroll = rememberScrollState()
    val places = remember(story) { StoryParagraphPlaces(story.paragraphs.size) }
    ToolsStoryScreenHold(narrator, scroll, places)
    // Read off the main thread; the voice takes longer than this to get ready.
    val following by produceState(false, context) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { StoryPlaceConfig.load(context).enabled }
    }
    if (following) FollowStory(narrator.paragraph, places, scroll)

    val buttons: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            ToolsButton("‹ All stories", modifier = Modifier.weight(1f), onClick = ::backToLibrary)
            ToolsButton(
                if (narrator.phase != ToolsNarrationPhase.IDLE) "Stop reading" else "Read aloud",
                primary = true, enabled = narrator.ready, modifier = Modifier.weight(1f),
            ) {
                if (narrator.phase != ToolsNarrationPhase.IDLE) narrator.stop()
                else narrator.read(story, policy, byParagraph = following)
            }
        }
    }
    Column(Modifier.widthIn(max = 1000.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        // Above the text and not on it: while the text follows the voice, "Stop reading" stays where it was tapped.
        if (following) buttons()
        Column(Modifier.fillMaxWidth().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            if (!following) buttons()
            ToolsStatus(narrator.message, active = narrator.phase == ToolsNarrationPhase.SPEAKING)
            if (narrator.failed) {
                ToolsButton("Retry narration") { narrator.initialize() }
            }
            ToolsText("Aesop & traditional tales · bundled on your Portal", secondary = true)
            Text("${story.emoji}  ${story.title}", color = LocalApprovedPalette.current.text,
                fontSize = 34.sp, lineHeight = 44.sp, fontWeight = FontWeight.Bold)
            val reading = narrator.paragraph
            story.paragraphs.forEachIndexed { i, paragraph ->
                val quiet = reading != null && reading != i
                Text(paragraph, color = LocalApprovedPalette.current.let { if (quiet) it.secondary else it.text },
                    fontSize = 26.sp, lineHeight = 43.sp,
                    modifier = if (!following) Modifier else Modifier.onPlaced {
                        places.top[i] = it.positionInParent().y.toInt()
                        places.height[i] = it.size.height
                    })
            }
        }
    }
}

/** Where each paragraph lies in the scrolled column. Written while placing and read when the voice moves on: no state. */
private class StoryParagraphPlaces(count: Int) {
    val top = IntArray(count)
    val height = IntArray(count)
    /** Counted, as the next scroll may start before the one it replaces has ended. */
    var ownScrolls by mutableStateOf(0)
    /** The page is scrolling by itself, after the voice. */
    val following: Boolean get() = ownScrolls > 0
}

/** Brings the [paragraph] being read into view, once. A finger that scrolls stops this and wins until the next one. */
@Composable
private fun FollowStory(paragraph: Int?, places: StoryParagraphPlaces, scroll: ScrollState) {
    val still = rememberReducedMotion()
    // Turning the Portal changes the viewport, and with it where the paragraph lies.
    LaunchedEffect(paragraph, scroll.viewportSize) {
        if (paragraph == null) return@LaunchedEffect
        val target = StoryPlace.scrollTo(places.top[paragraph], places.height[paragraph], scroll.value,
            scroll.viewportSize, scroll.maxValue) ?: return@LaunchedEffect
        places.ownScrolls++
        try {
            if (still) scroll.scrollTo(target) else scroll.animateScrollTo(target)
        } finally {
            places.ownScrolls--
        }
    }
}

internal enum class ToolsNarrationPhase { IDLE, STARTING, SPEAKING }

/**
 * When a story or a voice memo keeps the screen on. On Home's Tools tab nothing else does, and the photo frame covering
 * the page stops the voice or the recording. Only the page in front holds: a hidden tab stays composed.
 */
internal object ToolsScreenHold {
    /** A story that is only being looked at, counted from opening it or from the last scroll. */
    const val LOOKING_MS = 5 * 60_000L
    /** For a speech engine that never reports its end and a recording that was forgotten: then the usual timeout is back. */
    const val VOICE_MS = 15 * 60_000L

    /** [voiceMs]: since the reading began; [lookedMs]: since the story was opened or scrolled. */
    fun story(pageActive: Boolean, phase: ToolsNarrationPhase, voiceMs: Long, lookedMs: Long): Boolean =
        pageActive && ((phase != ToolsNarrationPhase.IDLE && voiceMs < VOICE_MS) || lookedMs < LOOKING_MS)

    /** Somebody scrolls. The page moving after the voice ([byItself]) is nobody, and doesn't start the 5 minutes again. */
    fun scrolledByHand(scrolling: Boolean, byItself: Boolean): Boolean = scrolling && !byItself

    /** Playback has an end of its own, so it is never cut short. */
    fun memo(pageActive: Boolean, recording: Boolean, playing: Boolean, voiceMs: Long): Boolean =
        pageActive && (playing || (recording && voiceMs < VOICE_MS))

    /**
     * [ask] runs beside [mode]: a room is being asked (a minute at most), or it said Allow and is listened to. The photo frame
     * over the page would end either, the question without a word.
     */
    fun intercom(pageActive: Boolean, mode: IntercomMode, ask: IntercomAskBook.Status): Boolean =
        mode != IntercomMode.IDLE || (pageActive && IntercomAskBook.sid(ask) != null)
}

/** 0 at once and whenever [since] changes, then [limitMs] once that long has passed: one wake-up, no ticking. */
@Composable
private fun rememberPassed(limitMs: Long, vararg since: Any?): Long {
    var passed by remember(*since) { mutableStateOf(0L) }
    LaunchedEffect(*since) {
        delay(limitMs)
        passed = limitMs
    }
    return passed
}

@Composable
private fun ToolsMemoScreenHold(recording: Boolean, playing: Boolean) {
    val pageActive = LocalApprovedLauncherPageActive.current
    ToolsVoiceInUse("notes", recording || playing)
    val voiceMs = rememberPassed(ToolsScreenHold.VOICE_MS, recording)
    if (ToolsScreenHold.memo(pageActive, recording, playing, voiceMs)) KeepInteractiveScreenAwake()
}

@Composable
private fun ToolsStoryScreenHold(narrator: ToolsStoryNarrator, scroll: ScrollState, places: StoryParagraphPlaces) {
    val pageActive = LocalApprovedLauncherPageActive.current
    ToolsVoiceInUse("stories", narrator.phase != ToolsNarrationPhase.IDLE)
    val voiceMs = rememberPassed(ToolsScreenHold.VOICE_MS, narrator.phase != ToolsNarrationPhase.IDLE)
    // Changes when a scroll starts and when it ends, not with every pixel.
    val lookedMs = rememberPassed(ToolsScreenHold.LOOKING_MS, pageActive,
        ToolsScreenHold.scrolledByHand(scroll.isScrollInProgress, byItself = places.following))
    if (ToolsScreenHold.story(pageActive, narrator.phase, voiceMs, lookedMs)) KeepInteractiveScreenAwake()
}

/** Engine readiness and utterance state come from Android results, never from the button alone. */
private class ToolsStoryNarrator(private val context: Context) {
    private val handler = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null
    private var engineGeneration = 0L
    private var released = false
    private var place: StoryPlace? = null
    private var readingPolicy: ToolsAudioSessionPolicy? = null
    private var readingRequest: Long? = null
    var ready by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var phase by mutableStateOf(ToolsNarrationPhase.IDLE)
        private set
    var message by mutableStateOf("Preparing narration…")
        private set
    /** The one being read aloud; always null for a story read in one piece. */
    var paragraph by mutableStateOf<Int?>(null)
        private set

    fun initialize() {
        if (released) return
        stop()
        val generation = ++engineGeneration
        runCatching { engine?.shutdown() }
        engine = null
        ready = false
        failed = false
        message = "Preparing narration…"
        runCatching {
            engine = TextToSpeech(context) { status ->
                handler.post {
                    if (!released && generation == engineGeneration) {
                        val current = engine
                        if (status != TextToSpeech.SUCCESS || current == null) {
                            initializationFailed("Narration is unavailable. Check this Portal's speech engine.")
                        } else {
                            runCatching {
                                val languageError = configureStoryNarrationLanguage(current::setLanguage)
                                if (languageError != null) {
                                    initializationFailed(languageError)
                                } else if (current.setSpeechRate(0.85f) == TextToSpeech.ERROR ||
                                    current.setOnUtteranceProgressListener(progressListener) == TextToSpeech.ERROR) {
                                    initializationFailed("Narration couldn't be prepared. Try again.")
                                } else {
                                    ready = true
                                    message = "Ready to read aloud"
                                }
                            }.onFailure {
                                initializationFailed("Narration couldn't be prepared. Try again.")
                            }
                        }
                    }
                }
            }
        }.onFailure {
            initializationFailed("Narration is unavailable. Check this Portal's speech engine.")
        }
    }

    private fun initializationFailed(reason: String) {
        ready = false
        failed = true
        message = reason
    }

    private val progressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = publish(utteranceId) { place, id ->
            if (place.started(id)) {
                paragraph = place.paragraph
                phase = ToolsNarrationPhase.SPEAKING
                message = "Reading aloud"
                logPiece("started", place.paragraph, place)
            }
        }
        override fun onDone(utteranceId: String?) = publish(utteranceId) { place, id ->
            // After the last piece the place knows no paragraph any more.
            val read = place.paragraph
            val done = place.done(id)
            if (done != StoryPlace.Done.IGNORED) logPiece("done", read, place)
            if (done == StoryPlace.Done.FINISHED) finish("Finished reading")
        }
        @Deprecated("Android compatibility callback")
        override fun onError(utteranceId: String?) = narrationError(utteranceId)
        override fun onError(utteranceId: String?, errorCode: Int) = narrationError(utteranceId)
        override fun onStop(utteranceId: String?, interrupted: Boolean) = publish(utteranceId) { place, id ->
            if (place.ended(id)) {
                dropWaitingPieces(place)
                finish("Narration stopped")
            }
        }
    }

    private fun narrationError(utteranceId: String?) = publish(utteranceId) { place, id ->
        if (place.ended(id)) {
            dropWaitingPieces(place)
            ready = false
            failed = true
            finish("Narration couldn't finish. Retry narration or keep reading.")
        }
    }

    /** The reading going on sorts out answers that belong to an earlier one ([StoryPlace]). */
    private fun publish(id: String?, update: (StoryPlace, String) -> Unit) {
        handler.post {
            val request = readingRequest
            val current = place
            if (!released && id != null && current != null &&
                request != null && readingPolicy?.accepts(request) == true) update(current, id)
        }
    }

    /** After one piece failed the engine would go on with the next. */
    private fun dropWaitingPieces(place: StoryPlace) {
        if (place.pieces.size > 1) runCatching { engine?.stop() }
    }

    /** The times of these lines show the pauses between paragraphs. */
    private fun logPiece(what: String, paragraph: Int?, place: StoryPlace) {
        paragraph?.let { Log.i("HearthpaneStory", "paragraph ${it + 1} of ${place.pieces.size} $what") }
    }

    private fun finish(status: String) {
        place = null
        paragraph = null
        readingRequest = null
        readingPolicy = null
        phase = ToolsNarrationPhase.IDLE
        message = status
    }

    /** [byParagraph]: one queued piece for each paragraph, so that [paragraph] is known; else the story in one piece. */
    fun read(story: Stories.Story, policy: ToolsAudioSessionPolicy, byParagraph: Boolean) {
        val current = engine ?: return
        if (!ready || released) return
        stop()
        val request = policy.begin() ?: return
        readingPolicy = policy
        readingRequest = request
        val next = StoryPlace("tools-story-$engineGeneration-$request", story, byParagraph)
        place = next
        phase = ToolsNarrationPhase.STARTING
        message = "Starting narration…"
        val accepted = runCatching {
            next.pieces.withIndex().all { (i, text) ->
                val queue = if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                current.speak(text, queue, null, next.id(i)) != TextToSpeech.ERROR
            }
        }.getOrDefault(false)
        if (!accepted) {
            dropWaitingPieces(next)
            ready = false
            failed = true
            finish("Narration couldn't start. Retry narration or keep reading.")
        }
    }

    fun stop() {
        readingPolicy?.invalidate()
        place = null
        paragraph = null
        readingRequest = null
        readingPolicy = null
        val wasReading = phase != ToolsNarrationPhase.IDLE
        phase = ToolsNarrationPhase.IDLE
        runCatching { engine?.stop() }
        if (wasReading) message = "Narration stopped"
    }

    fun release() {
        released = true
        engineGeneration++
        stop()
        runCatching { engine?.shutdown() }
        engine = null
        ready = false
    }
}

private fun toolsMicrophoneGranted(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

@Suppress("DEPRECATION")
private fun toolsLocalIp(context: Context): String = runCatching {
    val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    val address = wifi?.connectionInfo?.ipAddress ?: 0
    if (address == 0) "" else listOf(0, 8, 16, 24).joinToString(".") {
        ((address shr it) and 0xff).toString()
    }
}.getOrDefault("")

/** A retained hidden tab has a CREATED owner; either boundary immediately retires foreground work. */
@Composable
private fun rememberToolsAudioSessionPolicy(onInactive: () -> Unit): ToolsAudioSessionPolicy {
    val owner = LocalLifecycleOwner.current
    val pageActive = LocalApprovedLauncherPageActive.current
    val stop by rememberUpdatedState(onInactive)
    val policy = remember { ToolsAudioSessionPolicy() }
    DisposableEffect(owner, pageActive, policy) {
        fun refresh() {
            val foreground = pageActive && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            policy.updateForeground(foreground)
            if (!foreground) stop()
        }
        val observer = LifecycleEventObserver { _, _ -> refresh() }
        owner.lifecycle.addObserver(observer)
        refresh()
        onDispose {
            owner.lifecycle.removeObserver(observer)
            policy.updateForeground(false)
            stop()
        }
    }
    DisposableEffect(policy) {
        onDispose {
            policy.dispose()
            stop()
        }
    }
    return policy
}

/** Foreground-only requests; stopping or replacing a request retires its callbacks. */
internal class ToolsAudioSessionPolicy {
    private var foreground = false
    private var disposed = false
    private var generation = 0L

    fun updateForeground(active: Boolean) {
        if (foreground && !active) invalidate()
        foreground = active && !disposed
    }

    fun begin(): Long? = if (foreground && !disposed) ++generation else null

    fun accepts(request: Long): Boolean =
        foreground && !disposed && request == generation

    fun invalidate() {
        generation++
    }

    fun dispose() {
        invalidate()
        foreground = false
        disposed = true
    }
}
