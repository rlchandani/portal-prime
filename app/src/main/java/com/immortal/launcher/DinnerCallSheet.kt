/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

/** Quick controls / Tools tile for the integrator (QC(icon, label, description) on Home). */
internal object DinnerCallTile {
  const val ICON = "megaphone"
  const val LABEL = "Call everyone"
  const val DESCRIPTION = "Chime and say a message in every room"
}

internal object DinnerColors {
  val Glyph = Color(0xFFF2D58A)
  val GlyphBackground = Color(0xFF4A4535)
  val Ok = Color(0xFF66C49E)
  val Quiet = Color(0xFFB8B8B8)
  val Bad = Color(0xFFFF747D)
  val Scrim = Color(0x99000000)
}

private sealed class DinnerStage {
  object Presets : DinnerStage()
  object Compose : DinnerStage()
  data class Result(val id: String) : DinnerStage()
  data class Ping(val id: String) : DinnerStage()
}

/**
 * The Call everyone sheet: six presets, Type a message (40 characters), Ping, then per-room
 * results with replies. Integrator: render over Home when the Quick controls / Tools tile is
 * tapped, e.g. `if (showDinner) DinnerCallSheet(onDismiss = { showDinner = false })`.
 */
@Composable
internal fun DinnerCallSheet(onDismiss: () -> Unit) {
  val context = LocalContext.current
  var stage by remember { mutableStateOf<DinnerStage>(DinnerStage.Presets) }
  val peers by DinnerCall.peers.collectAsState()
  val book by DinnerCall.book.collectAsState()
  val selfId = remember { DinnerCall.selfId(context) }
  val ready = remember { DinnerCall.householdReady(context) }
  val online = remember { DinnerOnline(ask = { isOnline(context) }, greet = { DinnerCall.hello(context, force = true) }) }
  val offline by online.offline.collectAsState()
  val owner = LocalLifecycleOwner.current
  LaunchedEffect(online, owner) { owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { online.watch() } }
  val others = peers.filter { it.id != selfId }
  // Read while the presets are looked at, so that the chips are there with the field.
  val typedBefore = remember { TypedAnnouncements.of(context) }
  val typedAgain by typedBefore.state.collectAsState()
  LaunchedEffect(typedBefore) { typedBefore.refresh() }
  fun send(message: DinnerMessage) {
    val sent = DinnerCall.sendFromPortal(context, message) ?: return
    typedBefore.sent(message, guests = GuestMode.isOn())
    stage = if (message.kind == DinnerKind.PING) DinnerStage.Ping(sent.id) else DinnerStage.Result(sent.id)
  }
  Box(Modifier.fillMaxSize()) {
    when (val s = stage) {
      DinnerStage.Presets -> Sheet(onScrim = onDismiss) {
        if (!ready || others.isEmpty()) DinnerEmptyState(onDismiss)
        else DinnerPresetPane(
            toLine = DinnerCopy.toLine(others.map { it.name }, others.filter { it.quiet == true }.map { it.name }, offline),
            enabled = !offline, offline = offline, onClose = onDismiss,
            onPreset = { send(it) }, onPreview = { DinnerCall.preview(context, it) },
            onCompose = { stage = DinnerStage.Compose }, onPing = { send(DinnerMessage.ping()) })
      }
      DinnerStage.Compose -> {
        val tight = TypedAgainLayout.tight(typedAgain.on, currentLayoutClass())
        Sheet(onScrim = null, tight = tight) {
          DinnerComposePane(targets = others.map { it.name }, onCancel = { stage = DinnerStage.Presets }, onSend = { send(it) },
              again = typedAgain.shown(guests = rememberGuestHides(GuestContent.NOTES)), onForget = typedBefore::forget, tight = tight)
        }
      }
      is DinnerStage.Result -> {
        DisposableEffect(s.id) { DinnerCall.visibleSendId = s.id; onDispose { DinnerCall.visibleSendId = null } }
        book.find(s.id)?.let { DinnerResultDialog(it, onRetry = { room -> DinnerCall.retry(context, s.id, room) }, onDone = onDismiss) }
      }
      is DinnerStage.Ping -> {
        val send = book.find(s.id)
        LaunchedEffect(send?.pending) { if (send?.pending == false) { delay(PING_TOAST_MS); onDismiss() } }
        send?.let { DinnerPingToast(it, onRetry = { room -> DinnerCall.retry(context, s.id, room) }) }
      }
    }
  }
}

private const val PING_TOAST_MS = 3_000L

/** House Wi-Fi is enough: the other rooms are on it, so internet isn't needed. Asked off the main thread. */
private fun isOnline(context: Context): Boolean = runCatching {
  val cm = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching true
  cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true ||
      cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
}.getOrDefault(true)

@Composable
private fun Sheet(onScrim: (() -> Unit)?, tight: Boolean = false, content: @Composable BoxScope.() -> Unit) {
  Box(Modifier.fillMaxSize().background(DinnerColors.Scrim).then(
      if (onScrim != null) Modifier.clickable(remember { MutableInteractionSource() }, null, role = Role.Button, onClick = onScrim)
          .semantics { contentDescription = "Close" } else Modifier))
  Box(Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, top = if (tight) TypedAgainLayout.SHEET_TOP.dp else 108.dp, bottom = 24.dp)) {
    val shape = RoundedCornerShape(36.dp)
    Box(Modifier.fillMaxSize().clip(shape).background(ApprovedHomePalette.Background).border(1.dp, ApprovedHomePalette.Border, shape)
        .blockScrimTaps().padding(if (tight) TypedAgainLayout.SHEET_PADDING.dp else 40.dp), content = content)
  }
}

@Composable
internal fun DinnerGlyph(name: String, size: Int, tint: Color = DinnerColors.Glyph, background: Color = DinnerColors.GlyphBackground) {
  Box(Modifier.size(size.dp).clip(CircleShape).background(background), contentAlignment = Alignment.Center) {
    Icon(painterResource(DinnerIcons.resource(name)), contentDescription = null, tint = tint, modifier = Modifier.size((size * 0.46f).dp))
  }
}

@Composable
private fun SheetHeader(title: String, line: String, lineIcon: String, warn: Boolean, trailing: @Composable () -> Unit) {
  val layout = currentLayoutClass()
  val lineRow: @Composable (Modifier) -> Unit = { m ->
    Icon(painterResource(DinnerIcons.resource(lineIcon)), null, tint = if (warn) DinnerColors.Bad else ApprovedHomePalette.Secondary,
        modifier = Modifier.size(28.dp))
    Text(line, color = if (warn) DinnerColors.Bad else ApprovedHomePalette.Secondary, fontSize = 24.sp,
        lineHeight = if (layout.compactPortrait) DinnerSheetHeaderLayout.LINE_HEIGHT_SP.sp else TextUnit.Unspecified,
        modifier = m, maxLines = DinnerSheetHeaderLayout.lineMaxLines(layout), overflow = TextOverflow.Ellipsis)
  }
  if (layout.compactPortrait) {
    // The Mini upright: who it reaches gets its own line under the title instead of ~200 dp beside it.
    Column(Modifier.fillMaxWidth().padding(bottom = 28.dp)) {
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = ApprovedHomePalette.Text, fontSize = 44.sp, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        trailing()
      }
      // Top-aligned: a two-line line keeps its icon beside the first line.
      Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.Top) {
        lineRow(Modifier.weight(1f).padding(start = 14.dp))
      }
    }
    return
  }
  // The title keeps its one line; who it reaches takes what's left beside it (right-aligned, as
  // shipped) and ellipsizes there, rather than squeezing the title onto two lines on the Mini turned.
  Row(Modifier.fillMaxWidth().padding(bottom = 32.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(title, color = ApprovedHomePalette.Text, fontSize = 44.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
    Row(Modifier.weight(1f).padding(start = 24.dp, end = 32.dp), horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically) {
      lineRow(Modifier.weight(1f, fill = false).padding(start = 14.dp))
    }
    trailing()
  }
}

/**
 * Who a call reaches, under or beside the sheet title (pure, JVM-tested). On the Mini upright it has
 * its own full-width line, so a long one ("Living Area is in quiet hours, so it shows without
 * sound") wraps to a second line there instead of ending in "…". Beside the title it keeps one line.
 */
internal object DinnerSheetHeaderLayout {
  /** Upright only: two lines of 24 sp a touch apart; elsewhere the shipped single line is unchanged. */
  const val LINE_HEIGHT_SP = 32

  fun lineMaxLines(cls: LayoutClass): Int = if (cls.compactPortrait) 2 else 1

  /** The upright line's width in a window [windowDp] wide: sheet margins 24, padding 40, icon 28 + 14. */
  fun uprightLineRoom(windowDp: Int): Int = windowDp - 2 * 24 - 2 * 40 - 28 - 14

  /** 24 sp regular, generously 0.55 em a character. */
  val LINE = CompactRowFit.Spec(charDp = 24 * 0.55, chromeDp = 0.0)
}

/**
 * The preset tiles' grid and size per window (pure, JVM-tested). The Portal+ keeps its 3 × 2 grid
 * of tall tiles; the Mini upright gets 2 × 3 (three tiles left ~130 dp for 44 sp words) and the Mini
 * turned keeps 3 × 2, both with the glyph beside the words (their ~190 / ~135 dp tall tiles can't stack them).
 */
internal object DinnerPresetLayout {
  data class Tile(val columns: Int, val padding: Int, val glyph: Int, val textSp: Int, val lineSp: Int, val glyphBeside: Boolean)

  val LARGE = Tile(columns = 3, padding = 40, glyph = 132, textSp = 44, lineSp = 52, glyphBeside = false)
  // Upright the 2 × 3 tiles are ~190 dp tall: a glyph stacked over two lines of words cut them off,
  // so the glyph sits beside the words there too.
  val PORTRAIT = Tile(columns = 2, padding = 22, glyph = 72, textSp = 30, lineSp = 36, glyphBeside = true)
  val LANDSCAPE = Tile(columns = 3, padding = 18, glyph = 64, textSp = 30, lineSp = 36, glyphBeside = true)

  fun of(cls: LayoutClass): Tile = when (cls) {
    LayoutClass.LARGE -> LARGE
    LayoutClass.COMPACT_PORTRAIT -> PORTRAIT
    LayoutClass.COMPACT_LANDSCAPE -> LANDSCAPE
  }

  /** The spacer between a stacked glyph and its words, dp. */
  fun stackGap(cls: LayoutClass): Int = if (cls.compact) 20 else 30

  /** Height a tile's content needs with its words on their two lines (the tile must be at least this tall). */
  fun contentHeight(tile: Tile, stackGap: Int): Int {
    val words = 2 * tile.lineSp
    return 2 * tile.padding + if (tile.glyphBeside) maxOf(tile.glyph, words) else tile.glyph + stackGap + words
  }

  /** Width left for a tile's words in a pane [paneDp] wide with [gapDp] between tiles. */
  fun textWidth(tile: Tile, paneDp: Int, gapDp: Int = 18): Int {
    val tileW = (paneDp - gapDp * (tile.columns - 1)) / tile.columns
    return tileW - 2 * tile.padding - if (tile.glyphBeside) tile.glyph + 18 else 0
  }
}

@Composable
private fun RoundButton(icon: String, label: String, onClick: () -> Unit) {
  Box(Modifier.size(76.dp).clip(CircleShape).background(ApprovedHomePalette.Chrome)
      .tvFocusable(CircleShape, onClick = onClick), contentAlignment = Alignment.Center) {
    Icon(painterResource(DinnerIcons.resource(icon)), contentDescription = label, tint = ApprovedHomePalette.Text, modifier = Modifier.size(30.dp))
  }
}

@Composable
private fun DinnerPresetPane(
    toLine: String, enabled: Boolean, offline: Boolean, onClose: () -> Unit,
    onPreset: (DinnerMessage) -> Unit, onPreview: (DinnerMessage) -> Unit, onCompose: () -> Unit, onPing: () -> Unit,
) {
  Column(Modifier.fillMaxSize()) {
    SheetHeader("Call everyone", toLine, if (offline) "wifi" else "display", warn = offline) { RoundButton("x", "Close", onClose) }
    val layout = currentLayoutClass()
    val tile = DinnerPresetLayout.of(layout)
    DinnerPresets.all.chunked(tile.columns).forEach { row ->
      Row(Modifier.fillMaxWidth().weight(1f).padding(bottom = 18.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        row.forEach { preset ->
          val message = DinnerMessage.preset(preset.id)!!
          val shape = RoundedCornerShape(30.dp)
          val tileModifier = Modifier.weight(1f).fillMaxHeight().clip(shape).background(ApprovedHomePalette.Card)
              .border(1.dp, ApprovedHomePalette.Border, shape)
              .tvFocusable(shape, enabled = enabled, onLongClick = { onPreview(message) }) { onPreset(message) }
              .padding(tile.padding.dp)
          val words: @Composable () -> Unit = {
            Text(preset.text, color = ApprovedHomePalette.Text.copy(alpha = if (enabled) 1f else .4f), fontSize = tile.textSp.sp,
                lineHeight = tile.lineSp.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
          }
          if (tile.glyphBeside) Row(tileModifier, verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            DinnerGlyph(preset.icon, tile.glyph)
            words()
          } else Column(tileModifier, verticalArrangement = Arrangement.Center) {
            DinnerGlyph(preset.icon, tile.glyph)
            Spacer(Modifier.height(DinnerPresetLayout.stackGap(layout).dp))
            words()
          }
        }
      }
    }
    val type: @Composable (Modifier) -> Unit = {
      CallRow("keyboard", "Type a message", "Up to ${DinnerMessage.MAX_CUSTOM} characters", enabled, it, onCompose)
    }
    val ping: @Composable (Modifier) -> Unit = { CallRow("bell", "Ping", "Just the chime, no words", enabled, it, onPing) }
    if (layout.compactPortrait) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(18.dp)) {
      type(Modifier.fillMaxWidth())
      ping(Modifier.fillMaxWidth())
    } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
      type(Modifier.weight(1f))
      ping(Modifier.weight(1f))
    }
    Text("Touch and hold a message to hear it here first.", color = ApprovedHomePalette.Secondary, fontSize = 22.sp,
        modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 22.dp))
  }
}

@Composable
private fun CallRow(icon: String, title: String, detail: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
  val shape = RoundedCornerShape(26.dp)
  Row(modifier.clip(shape).border(2.dp, ApprovedHomePalette.Border, shape).tvFocusable(shape, enabled = enabled, onClick = onClick)
      .padding(horizontal = 30.dp, vertical = 20.dp), verticalAlignment = Alignment.CenterVertically) {
    DinnerGlyph(icon, 76, tint = ApprovedHomePalette.Text, background = ApprovedHomePalette.Chrome)
    Column(Modifier.padding(start = 24.dp)) {
      Text(title, color = ApprovedHomePalette.Text, fontSize = 30.sp, fontWeight = FontWeight.Medium,
          maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(detail, color = ApprovedHomePalette.Secondary, fontSize = 22.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
  }
}

@Composable
private fun DinnerEmptyState(onClose: () -> Unit) {
  Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
    DinnerGlyph("display", 132)
    Text("No other Portals to call yet", color = ApprovedHomePalette.Text, fontSize = 40.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(top = 36.dp))
    Text("Call everyone reaches the other Portals on your home Wi-Fi. Pair one from Portal Toolkit on your phone, then it shows up here.",
        color = ApprovedHomePalette.Secondary, fontSize = 24.sp, lineHeight = 34.sp,
        modifier = Modifier.padding(top = 16.dp, bottom = 40.dp).fillMaxWidth(0.6f))
    ApprovedHomePillButton("Close", onClick = onClose)
  }
}
