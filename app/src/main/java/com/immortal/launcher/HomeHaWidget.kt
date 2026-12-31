/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.immortal.launcher.ui.components.OnResume
import java.net.URL
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.drop
import org.json.JSONObject

/**
 * Home Assistant control widget ([HaConfig] + [HaClient]). Renders a tile per pinned entity showing
 * its on/off state; tapping toggles it via HA's REST service call. The tile flips at once, then
 * [HaTileTruth] holds it to what Home Assistant answers: a tap that failed goes back and says so.
 * Polls the state of the shown tiles every 30s ([HaCardTiles]) and says how many more there are.
 * Requires a base URL + long-lived token — shows a "connect" prompt until configured.
 * This is the read/control path, distinct from the publish-only MQTT integration.
 */
@Composable
internal fun ImmortalHaWidget(modifier: Modifier = Modifier, maxTileRows: Int = 3) {
  val context = androidx.compose.ui.platform.LocalContext.current
  var dashboardConfigured by remember { mutableStateOf(HomeDashboardConfig.configured(context)) }
  var target by remember { mutableStateOf(haWidgetTarget(context)) }
  OnResume {
    dashboardConfigured = HomeDashboardConfig.configured(context)
    target = haWidgetTarget(context)
  }
  // A connection adopted while Home is on screen (Settings sync of the connection, fleet ha_adopt).
  val haRevision by HaConfig.revision.collectAsState()
  LaunchedEffect(haRevision) { target = haWidgetTarget(context) }
  val controlCenter = target == HomeRefinements.HaWidgetTarget.CONTROL_CENTER
  // In-window layer when Home provides it (flag on); otherwise the separate Activity, unchanged.
  val openControlCenter: () -> Unit = LocalOpenControlCenter.current ?: { ControlCenterActivity.open(context) }
  if (dashboardConfigured) {
    val openHome: () -> Unit = if (controlCenter) openControlCenter else { { HomeDashboardActivity.openDashboard(context) } }
    ImmortalWidgetShell(title = "Home Assistant", openPage = "ha", modifier = modifier,
        onOpen = openHome, duplicatesBodyAction = true) {
      HaDashboardBody(if (controlCenter) "Open Home Control" else "Open dashboard", openHome)
    }
    return
  }
  val scope = androidx.compose.runtime.rememberCoroutineScope()
  var entities by remember { mutableStateOf(HaConfig.entities(context)) }
  var configured by remember { mutableStateOf(HaConfig.isConfigured(context)) }
  OnResume {
        entities = HaConfig.entities(context)
        configured = HaConfig.isConfigured(context)
  }
  LaunchedEffect(haRevision) { configured = HaConfig.isConfigured(context) }
  val link = remember { HaCardLink(context.applicationContext) }
  val tiles = remember {
    HaTileRunner(haRevision, link, time = { SystemClock.elapsedRealtime() })
  }
  // The household's Control Center settings: what asks first and what kids mode hides.
  var settings by remember { mutableStateOf(ControlCenterConfig.load(context)) }
  // The car Control Center found: its switches are kept away in kids mode too.
  var car by remember { mutableStateOf(CcTeslaIds.NONE) }
  val readRules = { now: ControlCenterConfig.Settings ->
    settings = now
    haHouseRules(context.applicationContext, now).also { car = it.car }
  }
  OnResume { readRules(ControlCenterConfig.load(context)) }
  val taps = remember(tiles) {
    HaCardTaps(object : HaCardTaps.Port {
      override val truth get() = tiles.truth
      override fun rules() = readRules(ControlCenterConfig.load(context))
      override fun now() = SystemClock.uptimeMillis()
      override fun known(id: String) = ControlCenter.state(context.applicationContext).value.sceneMembers[id]
      override suspend fun look(ids: List<String>, got: (List<HaClient.EntityState>) -> Unit) = link.look(ids, got)
      override fun start(work: suspend () -> Unit) = scope.launch { work() }
      override fun tap(id: String, to: HaAim?) { scope.launch { tiles.tap(id, to) } }
      override fun refuse(id: String, kids: Boolean) { scope.launch { tiles.refuse(id, kids) } }
      override fun agreed(action: HaDashboardSession.Action) = rememberYes(context.applicationContext, action)
      override fun doors(ids: Set<String>) = ControlCenterConfig.forgetYes(context.applicationContext, ids)
    })
  }
  // No answer is no: the screen turned, the screensaver came, or Home shows another tab or widget page.
  HaQuestionLeaves(taps::dismiss)
  val inFront = LocalApprovedLauncherPageActive.current && LocalApprovedWidgetPageInput.current
  LaunchedEffect(taps, inFront) { if (!inFront) taps.dismiss() }
  // The page's own lifecycle stops for another tab or widget page. The host's is watched too (another app, screen
  // off): the page learns of that by composing, which has stopped by then.
  val page = LocalLifecycleOwner.current
  val host = LocalApprovedLauncherHostOwner.current
  DisposableEffect(page, host, tiles) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) taps.dismiss()
      if (event == Lifecycle.Event.ON_STOP) tiles.hidden()
    }
    val watched = listOfNotNull(page, host).distinct()
    watched.forEach { it.lifecycle.addObserver(observer) }
    onDispose { watched.forEach { it.lifecycle.removeObserver(observer) } }
  }
  LaunchedEffect(haRevision) { taps.dismiss(); tiles.connectionIs(haRevision) }
  val card = remember(entities, maxTileRows) { HaCardTiles.of(entities, maxTileRows) }
  val ids = card.ids
  LaunchedEffect(tiles, ids) { taps.dismiss(); tiles.shows(ids) }
  produceHomeState(Unit, ids, configured, haRevision) {
    tiles.connectionIs(haRevision)
    tiles.shows(ids)
    while (true) {
      readRules(withContext(Dispatchers.IO) { ControlCenterConfig.load(context) })
      tiles.readAll(ids)
      taps.recheck()
      homeRefreshDelay(30_000L)
    }
  }
  val open: () -> Unit = { context.openApprovedHomeSettings("ha") }
  val openDashboard: () -> Unit = { context.openApprovedHomeSettings("ha-dashboard") }
  ImmortalWidgetShell(title = "Home Assistant", openPage = "ha", onOpen = if (controlCenter) openControlCenter else null,
      modifier = modifier.tvFocusableRow { if (controlCenter) openControlCenter() else open() },
      // The heading's button leads where a tap on the card does.
      more = if (configured) card.more else 0) {
    when {
      !configured -> HaConnectPrompt(open)
      entities.isEmpty() -> ApprovedHomeWidgetMessage("Add entities to control")
      else -> {
        val truth = tiles.truth
        taps.question?.let { HaCardQuestion(it, taps) }
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
          // Two tiles per row; row count scales with the widget's height.
          card.rows.forEach { pair ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
              pair.forEach { ent ->
                val id = ent.entityId
                val displayName = ent.name.ifBlank { truth.last(id)?.friendlyName ?: id }
                val view = truth.view(id)
                // Read-only entities (sensors, weather, presence) show a value, no control.
                if (remember(id) { HaTileTruth.isReadOnly(id) }) {
                  HaSensorTile(
                      name = displayName,
                      value = truth.value(id),
                      dim = view.dim,
                      modifier = Modifier.weight(1f).tvFocusableRow { openDashboard() },
                  )
                } else {
                  val hidden = HaCardTaps.hidden(id, truth.last(id), HaDashboardGuard.Rules(settings, car = car))
                  HaTile(
                      name = displayName,
                      view = if (hidden) HaTileTruth.NOT_HERE else taps.view(id, view),
                      enabled = !hidden,
                      // Scenes are momentary (no on/off) — a tap just runs them.
                      momentary = HaTileTruth.isScene(id),
                      modifier = Modifier.weight(1f),
                  ) { taps.tap(id) }
                }
              }
              if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
          }
        }
      }
    }
  }
}

/** "Open Back door?" as on the Home Assistant page, in Home's own dialog. No Close button: here that word moves the door. */
@Composable
private fun HaCardQuestion(q: HaDashboardGuard.Question, taps: HaCardTaps) {
  ApprovedHomeDialog(q.title, onDismiss = taps::cancel, closeButton = false, actions = {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
      ApprovedHomeTextButton("Cancel", onClick = taps::cancel)
      ApprovedHomeTextButton(q.confirm) { taps.confirm(q) }
    }
  }) {
    Text(q.text, color = ApprovedHomePalette.Secondary, fontSize = 23.sp, lineHeight = 32.sp,
        modifier = Modifier.drawBehind { taps.shown(q) })
  }
}

/** The tiles of the card, two a row: only these are asked for. [more] entities have none. */
internal data class HaCardTiles(val rows: List<List<HaConfig.Entity>>, val more: Int) {
  val ids: List<String> = rows.flatten().map { it.entityId }

  companion object {
    private const val PER_ROW = 2

    fun of(entities: List<HaConfig.Entity>, maxRows: Int): HaCardTiles {
      val rows = entities.chunked(PER_ROW).take(maxRows)
      return HaCardTiles(rows, entities.size - rows.sumOf { it.size })
    }
  }
}

/**
 * The card's requests. Reads go over [HaClient]; taps don't, because its calls may be sent again after a lost reply
 * and don't say whether Home Assistant refused.
 */
internal class HaCardLink(
    private val context: Context,
    private val io: CoroutineContext = Dispatchers.IO,
    private val replyTimeoutMs: Int = 12_000,
) : HaTileLink {
  override suspend fun read(ids: List<String>): List<HaClient.EntityState> = withContext(io) {
    val worker = currentCoroutineContext()
    HaClient.fetchStates(context, ids, checkCancelled = { worker.ensureActive() })
  }

  /** What must be known before a tap can be judged: in one request, or a few at a time where Home Assistant refuses that one. */
  suspend fun look(ids: List<String>, got: (List<HaClient.EntityState>) -> Unit) {
    withContext(io) { HaDashboardApi.fetchMembers(context, ids) }?.let { return got(it) }
    coroutineScope {
      val places = Semaphore(LOOKS_AT_ONCE)
      ids.forEach { id -> launch { places.withPermit { read(listOf(id)) }.takeIf { it.isNotEmpty() }?.let(got) } }
    }
  }

  override suspend fun runScene(id: String): HaReply = call(id, "turn_on")

  override suspend fun turn(id: String, on: Boolean): HaReply = call(id, if (on) "turn_on" else "turn_off")

  override suspend fun toggle(id: String): HaReply = call(id, "toggle")

  override suspend fun move(id: String, to: HaAim): HaReply = call(id, when (to) {
    HaAim.ON -> "open"
    HaAim.OFF -> "close"
    HaAim.STOP -> "stop"
  } + "_" + id.substringBefore('.'))

  private suspend fun call(id: String, service: String): HaReply = withContext(io) {
    if (!HaConfig.isConfigured(context)) return@withContext HaReply.REFUSED
    // Groups have no such services of their own.
    val domain = id.substringBefore('.', "").takeUnless { it.isEmpty() || it == "group" } ?: "homeassistant"
    val code = Http.postForOutcome("${HaConfig.baseUrl(context)}/api/services/$domain/$service",
        JSONObject().put("entity_id", id).toString(), HaConfig.authHeaders(context),
        readTimeoutMs = replyTimeoutMs, once = true).code
    when (code) {
      in 200..299 -> HaReply.DONE
      in 400..499 -> HaReply.REFUSED
      else -> HaReply.LOST
    }
  }

  private companion object { const val LOOKS_AT_ONCE = 4 }
}

/** A dashboard is set up: the card is one way into it. */
@Composable
internal fun HaDashboardBody(action: String, onOpen: () -> Unit) {
  Text("Your home dashboard", color = ApprovedHomePalette.Text, fontSize = 26.sp,
      lineHeight = 34.sp, fontWeight = FontWeight.Medium)
  Text("Open your rooms, devices and scenes.", color = ApprovedHomePalette.Secondary,
      fontSize = 22.sp, lineHeight = 30.sp, modifier = Modifier.padding(top = 14.dp))
  Spacer(Modifier.height(22.dp))
  ApprovedHomePillButton(action, onClick = onOpen)
}

/** What a tap on the card can do. No locks: they are only shown there ([HaTileTruth.isLock]). */
internal const val HA_CARD_OFFER = "Lights and scenes from Home Assistant."

/** Not connected yet (mock h4-after): what the card will show, and the one action that connects it. */
@Composable
internal fun HaConnectPrompt(onConnect: () -> Unit) {
  Text("Your home, at a glance", color = ApprovedHomePalette.Text, fontSize = 26.sp,
      lineHeight = 34.sp, fontWeight = FontWeight.Medium)
  Text(HA_CARD_OFFER, color = ApprovedHomePalette.Secondary,
      fontSize = 22.sp, lineHeight = 30.sp, modifier = Modifier.padding(top = 14.dp))
  Spacer(Modifier.height(22.dp))
  ApprovedHomePillButton("Connect", onClick = onConnect)
}

/** [HomeRefinements.haWidgetTarget] from the saved Home Assistant, Portal-mode and dashboard settings. */
internal fun haWidgetTarget(context: Context): HomeRefinements.HaWidgetTarget =
    HomeRefinements.haWidgetTarget(HaConfig.isConfigured(context), ControlCenterConfig.load(context).bannersOnly,
        HomeDashboardConfig.configured(context))

/**
 * One HA control tile: name + status line. Toggle entities show On/Off, a dash while unknown, and
 * lose their colour once the value is old; momentary entities (scenes) have no persistent state.
 */
@Composable
private fun HaTile(
    name: String,
    view: HaTileTruth.View,
    momentary: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onToggle: () -> Unit,
) {
  val palette = com.immortal.launcher.ui.theme.LocalApprovedPalette.current
  val bg = when {
    momentary -> ApprovedHomePalette.Selected
    view.on && !view.dim -> if (palette.dark) palette.selected
        else Color(0xFFD7EEE2)
    else -> ApprovedHomePalette.Chrome
  }
  val fg = if (view.dim) ApprovedHomePalette.Secondary else ApprovedHomePalette.Text
  val fgSub = ApprovedHomePalette.Secondary
  // Mock anatomy: glyph on its own line up top, then name over the state line — the tile reads
  // as an object (a lamp, a scene) rather than a labelled button.
  Column(
      modifier = modifier.heightIn(min = 150.dp).clip(RoundedCornerShape(17.dp)).background(bg)
          // Switched off, it keeps the tap from the card behind it, which would open the settings.
          .then(if (enabled) Modifier.tvFocusableRow { onToggle() } else Modifier.blockScrimTaps())
          .padding(20.dp),
      verticalArrangement = Arrangement.SpaceBetween,
  ) {
    ApprovedHomeIcon(if (momentary) "tools" else "bulb", Modifier.size(32.dp),
        if (palette.dark && view.on && !view.dim && !momentary) palette.green else fg)
    Column {
      Text(name, color = fg, fontSize = 23.sp, lineHeight = 30.sp,
          fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(
          view.status,
          color = if (view.failed) palette.error else fgSub,
          maxLines = 2,
          fontSize = 20.sp,
          lineHeight = 27.sp,
          modifier = Modifier.padding(top = 6.dp),
      )
    }
  }
}

/** A read-only HA value tile: big value + name underneath (sensor / weather / presence). No control. */
@Composable
private fun HaSensorTile(name: String, value: String, dim: Boolean, modifier: Modifier = Modifier) {
  Column(
      modifier = modifier.heightIn(min = 150.dp).clip(RoundedCornerShape(17.dp))
          .background(ApprovedHomePalette.Chrome)
          .padding(20.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Text(value, color = if (dim) ApprovedHomePalette.Secondary else ApprovedHomePalette.Text, fontSize = 26.sp, lineHeight = 35.sp,
        fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(name, color = ApprovedHomePalette.Secondary, fontSize = 22.sp, lineHeight = 30.sp,
        maxLines = 2, overflow = TextOverflow.Ellipsis)
  }
}
