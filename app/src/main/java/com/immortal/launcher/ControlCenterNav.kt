/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Immutable
import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf

/** The plan's two lenses on the same map (Live / Climate). */
internal enum class CcLens { LIVE, CLIMATE }

/** What slides in from the right: a room, then a device inside it (a back-stack). */
internal sealed interface CcSheet {
  data class Room(val roomId: String) : CcSheet
  data class Device(val entityId: String) : CcSheet
}

/** Centred modal dialogs; at most one at a time. */
internal sealed interface CcModal {
  /** Its covers changed while it was open, so it asks once more ([CcUi.askedAnew]). */
  val again: Boolean get() = false

  /** "Unlock the front door?" / "Shut off the water?" — [call] runs on confirm. */
  data class Confirm(val entityId: String, val call: CcCall, val title: String, val body: String, val confirmLabel: String) : CcModal
  /** Garage, gate or door open/close: shows its camera ([cameraId], may be null) before confirming; [words] is what it says. */
  data class Garage(val entityId: String, val call: CcCall, val cameraId: String?, val words: CcOpeningWords, val asked: String? = null,
      override val again: Boolean = false) : CcModal
  /** PIN pad for the alarm ([panelId] + [mode]) or for leaving kids mode ([panelId] null). */
  data class Pin(val panelId: String?, val mode: CcAlarmMode?, val title: String, val subtitle: String) : CcModal
  /** First run of a whole-house scene: what it will do, what's open. */
  data class ScenePreview(val sceneId: String, val asked: String? = null, override val again: Boolean = false) : CcModal
  /** Arming: what's open is checked first. */
  data class ArmCheck(val panelId: String, val mode: CcAlarmMode) : CcModal
}

/** What the plan card reads from [CcNav]: floor, lens and the highlighted room. */
@Immutable
internal data class CcPlanView(val floorId: String?, val lens: CcLens, val highlightRoom: String?, val pointing: Boolean = false)

/** Screen-local navigation (immutable; replaced, never mutated). */
@Immutable
internal data class CcNav(
    val screen: CcScreen = CcScreen.MAP,
    val floorId: String? = null,
    val lens: CcLens = CcLens.LIVE,
    val sheets: List<CcSheet> = emptyList(),
    val modal: CcModal? = null,
    /** Camera shown in the full view (Cameras screen), null = grid. */
    val cameraFull: String? = null,
    /** Room highlighted on the plan (open sheet or scene walk). */
    val highlightRoom: String? = null,
    /** [highlightRoom] is Jarvis pointing (no sheet): its edge pulses rather than breathes. */
    val pointing: Boolean = false,
) {
  val topSheet: CcSheet? get() = sheets.lastOrNull()
}

/**
 * What every screen calls to move around and act. Actions pass through [CcPolicy]: anything that
 * asks first opens its modal; everything else goes straight to [ControlCenter.send].
 */
@Stable
internal class CcUi(val context: Context, private val navState: MutableState<CcNav>, private val stateOf: () -> CcUiState,
                    now: () -> Long = SystemClock::uptimeMillis,
                    private val sendConfirmed: (CcCall, String?) -> Boolean = { call, asked -> ControlCenter.send(context, call, confirmed = true, asked = asked) },
                    private val houseNow: () -> CcUiState = { ControlCenter.state(context).value }) {
  /** The whole navigation; reading it in composition recomposes on ANY change (prefer the narrow reads below). */
  val nav: CcNav get() = navState.value
  private fun set(n: CcNav) { navState.value = if (n.pointing && n.highlightRoom == null) n.copy(pointing = false) else n }

  // Narrow reads: a composable reading one of these recomposes only when that part changes, so a
  // lens tap doesn't recompose the shell, the sheet host, the modal host or the parked screens.
  private val screenOf = derivedStateOf { navState.value.screen }
  private val floorOf = derivedStateOf { navState.value.floorId }
  private val planViewOf = derivedStateOf { navState.value.let { CcPlanView(it.floorId, it.lens, it.highlightRoom, it.pointing && it.sheets.isEmpty()) } }
  private val sheetsOf = derivedStateOf { navState.value.sheets }
  private val modalOf = derivedStateOf { navState.value.modal }
  private val cameraFullOf = derivedStateOf { navState.value.cameraFull }
  val screen: CcScreen get() = screenOf.value
  val floorId: String? get() = floorOf.value
  val planView: CcPlanView get() = planViewOf.value
  val sheets: List<CcSheet> get() = sheetsOf.value
  val topSheet: CcSheet? get() = sheetsOf.value.lastOrNull()
  val openModal: CcModal? get() = modalOf.value
  val cameraFull: String? get() = cameraFullOf.value

  private val spokenOf = mutableStateOf(navState.value.screen)
  /**
   * The screen accessibility services are told is showing: [screen], caught up a few frames after a
   * switch (see [CcScreenSlots]) so every semantics change of the switch (the parked screen leaving
   * the tree, the shown one joining, the header's heading, the tabs' "selected") lands on one later,
   * quiet frame instead of the switch frame.
   */
  val spokenScreen: CcScreen get() = spokenOf.value
  fun spoke(screen: CcScreen) { spokenOf.value = screen }

  /** Uptime of the last touch anywhere on the Control Center (background work waits for quiet). */
  @Volatile var lastInputAt: Long = 0L
    private set

  fun touched(now: Long) { lastInputAt = now }

  fun go(screen: CcScreen) {
    if (CcPolicy.screenHidden(screen, stateOf().settings)) return
    set(nav.copy(screen = screen, sheets = emptyList(), modal = null, cameraFull = null, highlightRoom = null))
  }
  fun floor(id: String) = set(nav.copy(floorId = id, sheets = emptyList(), highlightRoom = null))
  fun lens(l: CcLens) = set(nav.copy(lens = l))
  fun openRoom(roomId: String) = set(nav.copy(sheets = listOf(CcSheet.Room(roomId)), highlightRoom = roomId, pointing = false))
  /** Floating Jarvis points at [roomId]: the map on its floor, the room lit, no sheet over it. */
  fun pointAt(roomId: String, floorId: String?) = set(nav.copy(screen = CcScreen.MAP, floorId = floorId ?: nav.floorId,
      sheets = emptyList(), modal = null, highlightRoom = roomId, pointing = true))
  /** The pointing ended: drop the highlight unless the user already moved on to another room. */
  fun stopPointing(roomId: String) {
    if (nav.highlightRoom == roomId && nav.sheets.isEmpty()) set(nav.copy(highlightRoom = null, pointing = false))
    else if (nav.highlightRoom == roomId) set(nav.copy(pointing = false))
  }
  fun openDevice(entityId: String) = set(nav.copy(sheets = nav.sheets + CcSheet.Device(entityId)))
  fun back() = set(if (nav.modal != null) nav.copy(modal = null) else nav.copy(sheets = nav.sheets.dropLast(1),
      highlightRoom = if (nav.sheets.size <= 1) null else nav.highlightRoom))
  fun closeSheets() = set(nav.copy(sheets = emptyList(), highlightRoom = null))
  fun modal(m: CcModal?) = set(nav.copy(modal = m))
  fun camera(id: String?) = set(nav.copy(screen = CcScreen.CAMERAS, cameraFull = id))
  /** System Back: modal → sheet → camera full view → Home map. Returns false when nothing to close. */
  fun handleBack(): Boolean = when {
    nav.modal != null || nav.sheets.isNotEmpty() -> { back(); true }
    nav.cameraFull != null -> { set(nav.copy(cameraFull = null)); true }
    nav.screen != CcScreen.MAP -> { go(CcScreen.MAP); true }
    else -> false
  }

  /** Acts on [e] with [call], asking first where the household chose so. */
  fun act(e: CcEntity, call: CcCall, onResult: ((Boolean, String?) -> Unit)? = null) {
    val s = stateOf()
    if (CcPolicy.hidden(e, s.settings, s.sceneMembers) || CcPolicy.readOnly(e, s.settings)) return
    if (call.guard != CcGuard.NONE && s.settings.kids) return
    // Not asked about: the send gate refuses it and says so.
    if (CcPolicy.keptFromKids(e, call, s.settings, s.sceneMembers) { ControlCenterConfig.scenesSeen(context) }) {
      ControlCenter.runScene(context, e)
      return
    }
    when (val ask = CcPolicy.ask(e, call, s.settings, ControlCenterConfig.scenesSeen(context), s.sceneMembers)) {
      CcPolicy.Ask.NONE -> if (e.domain == "scene" || e.domain == "script") ControlCenter.runScene(context, e)
          else if (!ControlCenter.send(context, call, undoable = onResult == null, onResult = onResult)) onResult?.invoke(false, null)
      else -> askModal(e, call, ask, s)
    }
  }

  fun runScene(e: CcEntity) = act(e, CcCalls.run(e))

  /**
   * Jarvis asked for something that asks first ([CcJarvisHome.confirm]): show exactly the sheet a
   * tap would, never send. Kids-hidden or no-longer-asking calls show nothing (Jarvis already told
   * the user what happens; a call that stopped asking is left for them to repeat).
   */
  fun askFirst(e: CcEntity, call: CcCall) {
    val s = stateOf()
    if (CcPolicy.hidden(e, s.settings, s.sceneMembers) || CcPolicy.readOnly(e, s.settings)) return
    if (call.guard != CcGuard.NONE && s.settings.kids) return
    if (CcPolicy.keptFromKids(e, call, s.settings, s.sceneMembers) { ControlCenterConfig.scenesSeen(context) }) return
    val rule = CcPolicy.ask(e, call, s.settings, ControlCenterConfig.scenesSeen(context), s.sceneMembers)
    // Its own tile wouldn't ask, but nobody named it ([CcHomeRoute.split]).
    val ask = if (rule == CcPolicy.Ask.NONE && s.settings.askGarage && CcUnclear.waitsUnnamed(e, call, s.sceneMembers)) CcPolicy.Ask.CAMERA_CONFIRM else rule
    // Agreed to already, so "It asks only once" would be wrong here.
    if (ask != CcPolicy.Ask.NONE) askModal(e, call, ask, s, once = rule != CcPolicy.Ask.NONE)
  }

  private fun askModal(e: CcEntity, call: CcCall, ask: CcPolicy.Ask, s: CcUiState, once: Boolean = true) {
    when (ask) {
      CcPolicy.Ask.NONE -> Unit
      CcPolicy.Ask.CONFIRM -> modal(confirmFor(e, call))
      CcPolicy.Ask.CAMERA_CONFIRM -> cameraNear(e, s).let { cam ->
        modal(CcModal.Garage(e.id, call, cam, CcModalLogic.openingWords(e, call, cam != null, s.sceneMembers, once = once && !s.settings.kids),
            CcUnclear.asked(e, s.sceneMembers)))
      }
      CcPolicy.Ask.PIN -> modal(CcModal.Pin(e.id, CcAlarmMode.entries.firstOrNull { it.service == call.service }, "Disarm",
          "Alarm is ${e.state.replace('_', ' ')}"))
    }
  }

  /** For a modal that asks [CcModal.again]: the second half of a double tap on the first question must not answer it. */
  private val taps = QuestionTaps(now)

  /** [m] was drawn, with the line that says why it asks again. */
  fun askedAgainShown(m: CcModal) { if (m.again && nav.modal == m) taps.shown() }

  /**
   * True: the yes doesn't count. The covers changed while the question was open, so it is asked anew, or not at all, as
   * a tap would be now; or that happened just before and nobody can have read it yet.
   */
  fun askedAnew(e: CcEntity?, call: CcCall, asked: String?): Boolean {
    if (nav.modal?.again == true && taps.tooSoon()) return true
    if (e == null || !CcUnclear.changed(e, asked, stateOf().sceneMembers)) return false
    modal(null)
    act(e, call)
    taps.asked()
    when (val m = nav.modal) {
      is CcModal.Garage -> modal(m.copy(again = true))
      is CcModal.ScenePreview -> modal(m.copy(again = true))
      else -> Unit
    }
    return true
  }

  /** The engine knew of other covers before the screen did and refused: the question stays, the next tap asks anew. */
  private fun changedSince(e: CcEntity?, asked: String?): Boolean = houseNow().let { s ->
    e?.let { s.entity(it.id) }?.let { CcUnclear.changed(it, asked, s.sceneMembers) } == true
  }

  /** Sends a confirmed call (from a modal) and closes it. [asked]: what its question was about ([CcUnclear.asked]). */
  fun confirmed(call: CcCall, asked: String? = null) {
    val e = call.entityId?.let { stateOf().entity(it) }
    if (askedAnew(e, call, asked)) return
    if (e != null && (e.domain == "scene" || e.domain == "script")) ControlCenter.runScene(context, e, confirmed = true)
    else if (!sendConfirmed(call, asked) && changedSince(e, asked)) return
    modal(null)
  }

  private fun confirmFor(e: CcEntity, call: CcCall): CcModal = when {
    call.guard == CcGuard.CONFIRM -> CcTeslaCalls.confirm(stateOf().registry?.tesla?.label ?: CcTeslaIds.DEFAULT_LABEL, call)
        .let { (title, body, label) -> CcModal.Confirm(e.id, call, title, body, label) }
    e.domain == "scene" -> CcModal.ScenePreview(e.id, CcUnclear.asked(e, stateOf().sceneMembers))
    e.domain == "script" -> CcModal.Confirm(e.id, call, CcModalLogic.confirmTitle(e, call),
        "This Home Assistant script can arm, unlock or open things, so it asks first.", "Run")
    e.domain == "valve" -> CcModal.Confirm(e.id, call, CcModalLogic.confirmTitle(e, call),
        "${e.name} will ${if (call.service == "close_valve") "close" else "open"}.", if (call.service == "close_valve") "Shut off" else "Open")
    CcPolicy.plain(e.id) -> CcPhonePolicy.prompt(e, call, CcPolicy.Ask.CONFIRM, "", stateOf().sceneMembers)
        .let { (title, body, label) -> CcModal.Confirm(e.id, call, title, body, label) }
    else -> CcModal.Confirm(e.id, call, CcModalLogic.confirmTitle(e, call), lockLine(e), "Unlock")
  }

  private fun lockLine(e: CcEntity): String {
    val who = e.changedBy ?: stateOf().people.firstOrNull { it.attrs["user_id"] == e.userId }?.name
    return "Locked${who?.let { " by $it" } ?: ""}. Anyone at the door can open it once unlocked."
  }

  /** The camera that watches this garage: same plan room first, else a camera named like it. */
  private fun cameraNear(e: CcEntity, s: CcUiState): String? {
    val room = s.plan?.roomOf(e.id)
    val inRoom = room?.devices?.map { it.entityId }?.firstOrNull { it.startsWith("camera.") }
    return inRoom ?: s.entities.keys.firstOrNull { CcSheetLogic.garageCameraFits(e) && it.startsWith("camera.") && "garage" in it }
  }
}
