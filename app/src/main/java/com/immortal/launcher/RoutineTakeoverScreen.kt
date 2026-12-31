/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val HOLD_MS = 1_500 // README: press and hold 1.5 s; a tap only shows a hint
private const val HINT_MS = 2_200L

/**
 * The full-screen routine: picture cards, a time bar to Ready by, pips and hold-to-close. [onHoldClose] and
 * [onEndPreview] are what the close button does; the debug pictures pass their own and [onTick], so they never touch a real
 * routine.
 */
@Composable
internal fun RoutineTakeover(screen: RoutineScreen, kids: List<RoutineKid>, nowMs: Long, use24: Boolean,
    onHoldClose: () -> Unit = { RoutineEngine.holdClose() }, onEndPreview: () -> Unit = { RoutineEngine.endPreview() },
    onTick: (card: String, kid: String) -> Unit = { card, kid -> RoutineEngine.tick(card, kid) }) {
  val r = screen.routine
  val kid = screen.kidTab
  val ticked = screen.run.ticks[kid].orEmpty()
  val line = RoutineRunLogic.timeLine(screen.run, nowMs, use24)
  val cls = currentLayoutClass()
  val upright = RoutineTakeoverLayout.upright(cls)
  var hint by remember { mutableStateOf<String?>(null) }
  Box(Modifier.fillMaxSize().background(RoutineColors.Bg)) {
    Column(Modifier.fillMaxSize().padding(start = RoutineTakeoverLayout.SIDE_DP.dp, end = RoutineTakeoverLayout.SIDE_DP.dp,
        top = RoutineTakeoverLayout.TOP_DP.dp, bottom = RoutineTakeoverLayout.BOTTOM_DP.dp)) {
      if (upright) UprightHeader(screen, kids, nowMs, use24) else TopRow(screen, kids, nowMs, use24)
      Spacer(Modifier.height(24.dp))
      // Upright the tabs stand where the chime's text would be: it covers the time bar instead, wherever that is.
      Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column { TimeBar(line, upright) }
        if (upright) screen.chime?.let { ChimeBubble(it, screen.quiet, Modifier) }
      }
      Spacer(Modifier.height(RoutineTakeoverLayout.aboveCardsDp(cls).dp))
      CardGrid(r, kid, ticked, screen.lastTick, cls, Modifier.weight(1f)) { onTick(it, kid) }
      Footer(r, ticked, screen.preview, upright, hint, onHoldClose, onEndPreview) { hint = it }
    }
    // Upright there is no room beside the close button: the hint floats above it, so neither it nor the cards move.
    if (upright) hint?.let {
      HintBubble(it, Modifier.align(Alignment.BottomEnd).padding(start = RoutineTakeoverLayout.SIDE_DP.dp,
          end = RoutineTakeoverLayout.SIDE_DP.dp,
          bottom = (RoutineTakeoverLayout.BOTTOM_DP + RoutineTakeoverLayout.FOOTER_DP + 12).dp))
    }
    if (!upright) screen.chime?.let {
      ChimeBubble(it, screen.quiet, Modifier.align(Alignment.TopCenter).padding(top = 150.dp))
    }
    screen.kidCheer?.let { KidCheer(r, screen.run, it, kids) }
  }
}

/** What sp really are on this screen, with its font setting. */
@Composable
internal fun rememberGlass(): Glass {
  val density = LocalDensity.current
  return remember(density) { Glass { sp -> with(density) { sp.sp.toDp().value } } }
}

@Composable
private fun TopRow(screen: RoutineScreen, kids: List<RoutineKid>, nowMs: Long, use24: Boolean) {
  Row(Modifier.fillMaxWidth().height(96.dp), verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(28.dp)) {
    Column(Modifier.weight(1f)) {
      Text(screen.routine.name, color = RoutineColors.Text, fontSize = 54.sp, lineHeight = 64.sp,
          fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
      if (screen.preview) Text("Preview, ticks are not saved", color = RoutineColors.Sun, fontSize = 26.sp)
    }
    KidTabs(screen, kids)
    Text(RoutineDates.face(RoutineDates.minuteOfDay(nowMs), use24), color = RoutineColors.Text, fontSize = 84.sp,
        lineHeight = 88.sp, letterSpacing = (-2).sp)
  }
}

/** The upright Mini: name and clock on the first line, the children's tabs below them. */
@Composable
private fun UprightHeader(screen: RoutineScreen, kids: List<RoutineKid>, nowMs: Long, use24: Boolean) {
  val name = screen.routine.name
  val contentDp = (LocalConfiguration.current.screenWidthDp - 2 * RoutineTakeoverLayout.SIDE_DP).toFloat()
  val glass = rememberGlass()
  val type = remember(name, contentDp, glass) { RoutineTakeoverLayout.name(name, contentDp, glass) }
  Row(Modifier.fillMaxWidth().heightIn(min = 96.dp), verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(RoutineTakeoverLayout.HEADER_GAP_DP.dp)) {
    Column(Modifier.weight(1f)) {
      Text(name, color = RoutineColors.Text, fontSize = type.sp.sp, lineHeight = type.lineSp.sp,
          fontWeight = FontWeight.Bold, maxLines = type.maxLines, overflow = TextOverflow.Ellipsis)
      if (screen.preview) Text("Preview, ticks are not saved", color = RoutineColors.Sun, fontSize = 26.sp)
    }
    Text(RoutineDates.face(RoutineDates.minuteOfDay(nowMs), use24), color = RoutineColors.Text,
        fontSize = RoutineTakeoverLayout.CLOCK_SP.sp, lineHeight = 88.sp, letterSpacing = (-2).sp, textAlign = TextAlign.End,
        maxLines = 1, softWrap = false, modifier = Modifier.widthIn(min = RoutineTakeoverLayout.clockWidthDp(glass).dp))
  }
  if (screen.routine.kids.isEmpty()) return
  Spacer(Modifier.height(RoutineTakeoverLayout.TABS_GAP_DP.dp))
  val keys = RoutineRunLogic.kidKeys(screen.routine)
  if (keys.size < 2) { KidTabs(screen, kids); return }
  val names = keys.map { kidOf(kids, it).name }
  val tabs = remember(names, contentDp, glass) { RoutineTakeoverLayout.tabs(names, contentDp, glass) }
  Column(verticalArrangement = Arrangement.spacedBy(RoutineTakeoverLayout.TAB_GAP_DP.dp)) {
    keys.chunked(tabs.perRow).forEach { row ->
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(RoutineTakeoverLayout.TAB_GAP_DP.dp)) {
        row.forEach { KidTab(screen, kidOf(kids, it), it, tabs.nameSp, Modifier.weight(1f)) }
        repeat(tabs.perRow - row.size) { Spacer(Modifier.weight(1f)) }
      }
    }
  }
}

private fun kidOf(kids: List<RoutineKid>, id: String) = kids.firstOrNull { it.id == id } ?: RoutineKid(id, "Everyone", "everyone")

@Composable
private fun KidTabs(screen: RoutineScreen, kids: List<RoutineKid>) {
  val r = screen.routine
  val keys = RoutineRunLogic.kidKeys(r)
  if (keys.size < 2) {
    if (r.kids.isEmpty()) return
    val k = kidOf(kids, r.kids.first())
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      Image(painterResource(RoutinePictureRes.avatar(k.avatar)), null, Modifier.size(64.dp))
      Text(k.name, color = RoutineColors.Muted, fontSize = 30.sp)
    }
    return
  }
  Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    keys.forEach { id -> KidTab(screen, kidOf(kids, id), id) }
  }
}

/** One child's tab. With [stackedNameSp] (upright) the count stands under the name, which gets the whole width. */
@Composable
private fun KidTab(screen: RoutineScreen, k: RoutineKid, id: String, stackedNameSp: Int? = null, modifier: Modifier = Modifier) {
  val r = screen.routine
  val n = RoutineRunLogic.doneCount(r, screen.run, id)
  val on = id == screen.kidTab
  val shape = RoundedCornerShape(44.dp)
  val count = if (n == r.cards.size) "✓" else "$n/${r.cards.size}"
  val countColor = if (n == r.cards.size) RoutineColors.Green else RoutineColors.Muted
  Row(modifier.heightIn(min = RoutineTakeoverLayout.TAB_HEIGHT_DP.dp).clip(shape)
      .background(if (on) RoutineColors.Selected else RoutineColors.Card)
      .border(2.dp, if (on) RoutineColors.Text else RoutineColors.Border, shape)
      .semantics { role = Role.Tab; selected = on }
      .clickable(role = Role.Tab) { RoutineEngine.selectKid(id) }.padding(start = 12.dp, end = 26.dp),
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
    Image(painterResource(RoutinePictureRes.avatar(k.avatar)), null, Modifier.size(64.dp))
    if (stackedNameSp == null) {
      Text(k.name, color = RoutineColors.Text, fontSize = 30.sp, fontWeight = FontWeight.SemiBold)
      Text(count, color = countColor, fontSize = 24.sp)
    } else Column(Modifier.weight(1f)) {
      Text(k.name, color = RoutineColors.Text, fontSize = stackedNameSp.sp, lineHeight = (stackedNameSp + 5).sp,
          fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(count, color = countColor, fontSize = 24.sp, lineHeight = 28.sp, maxLines = 1)
    }
  }
}

@Composable
private fun TimeBar(line: RoutineRunLogic.TimeLine, upright: Boolean) {
  val fraction = rememberUpdatedState(line.fraction)
  // Upright the second text has its own line in every state, so the cards don't jump when "Time to go" comes.
  if (upright) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
      Text(line.main, color = if (line.late) RoutineColors.Sun else RoutineColors.Text, fontSize = 38.sp,
          fontWeight = FontWeight.SemiBold, maxLines = 1)
      Text("⌂ ${line.goal}", color = RoutineColors.Muted, fontSize = 28.sp, textAlign = TextAlign.End, maxLines = 1,
          overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    }
    Text(line.sub, color = RoutineColors.Muted, fontSize = 28.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
  } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
    Text(line.main, color = if (line.late) RoutineColors.Sun else RoutineColors.Text, fontSize = 38.sp, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.width(16.dp))
    // One line: with AM/PM in the goal it could wrap on the turned Mini with large text, and the cards would jump.
    Text(line.sub, color = RoutineColors.Muted, fontSize = 28.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f))
    Text("⌂ ${line.goal}", color = RoutineColors.Muted, fontSize = 28.sp)
  }
  Spacer(Modifier.height(14.dp))
  // The fraction is read only while drawing: a step of the bar measures and lays out nothing.
  Spacer(Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(20.dp))
      .background(if (line.late) RoutineColors.LateTrack else RoutineColors.Raised)
      .drawBehind {
        val width = (size.width * fraction.value).roundToInt().toFloat()
        val left = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
        val radius = minOf(20.dp.toPx(), width / 2)
        if (width > 0f) drawRoundRect(RoutineColors.Green, Offset(left, 0f), Size(width, size.height), CornerRadius(radius))
      })
}

/** Every child's cards open at the top, wherever the child before scrolled to. */
@Composable
internal fun rememberCardScroll(routine: String, kid: String): ScrollState = key(routine, kid) { rememberScrollState() }

/** The cards, and the space between them and the footer: cards that scroll run on into it under a shade. */
@Composable
private fun CardGrid(r: Routine, kid: String, ticked: List<String>, lastTick: String?, cls: LayoutClass, modifier: Modifier,
    onTick: (String) -> Unit) {
  BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
    val labels = r.cards.map { it.label }
    val glass = rememberGlass()
    val width = maxWidth.value
    val strip = RoutineTakeoverLayout.belowCardsDp(cls).dp
    val height = (maxHeight - strip).value
    val grid = remember(cls, width, height, labels, glass) { RoutineTakeoverLayout.grid(cls, width, height, labels, glass) }
    val scroll = rememberCardScroll(r.id, kid)
    val gap = RoutineTakeoverLayout.GRID_GAP_DP.dp
    // One or two cards stay card-sized in the middle instead of stretching across the room.
    Column(Modifier.width(grid.widthDp.dp).then(if (grid.scrolls) Modifier.verticalScroll(scroll) else Modifier.fillMaxHeight())
        .padding(bottom = strip),
        verticalArrangement = Arrangement.spacedBy(gap)) {
      r.cards.chunked(grid.columns).forEach { row ->
        Row(Modifier.fillMaxWidth().then(if (grid.scrolls) Modifier.height(grid.cardHeightDp.dp) else Modifier.weight(1f)),
            horizontalArrangement = Arrangement.spacedBy(gap)) {
          row.forEach { c -> PictureCard(c, c.id in ticked, c.id == lastTick, grid, Modifier.weight(1f).fillMaxHeight()) { onTick(c.id) } }
          repeat(grid.columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
      }
    }
    if (grid.scrolls) Spacer(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(strip).drawBehind {
      drawRect(MORE_BELOW, alpha = RoutineTakeoverLayout.moreBelow(scroll.value, scroll.maxValue, size.height))
    })
  }
}

private val MORE_BELOW = Brush.verticalGradient(listOf(RoutineColors.Bg.copy(alpha = 0f), RoutineColors.Bg))

@Composable
private fun PictureCard(c: RoutineCard, done: Boolean, fresh: Boolean, grid: RoutineTakeoverLayout.Grid, modifier: Modifier, onTap: () -> Unit) {
  val shape = RoundedCornerShape(grid.cornerDp.dp)
  val glass = rememberGlass()
  val label = remember(grid, c.label, glass) { RoutineTakeoverLayout.label(grid, c.label, glass) }
  val pictureMax = remember(grid, c.label, label, glass) { RoutineTakeoverLayout.pictureMaxDp(grid, c.label, label, glass).dp }
  val picScale by animateFloatAsState(if (done) 0.9f else 1f, tween(300), label = "pic")
  val pop = remember(c.id) { Animatable(1f) }
  LaunchedEffect(done, fresh) { if (done && fresh) { pop.snapTo(0.6f); pop.animateTo(1f, tween(350)) } }
  Box(modifier.clip(shape).background(if (done) RoutineColors.DoneCard else RoutineColors.Card)
      .border(2.dp, if (done) RoutineColors.Green else RoutineColors.Border, shape)
      .semantics { contentDescription = c.label + if (done) ", done" else "" }
      .clickable(role = Role.Button, onClick = onTap)) {
    Column(Modifier.fillMaxSize().padding(start = grid.padXDp.dp, end = grid.padXDp.dp, top = grid.padTopDp.dp, bottom = grid.padYDp.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(grid.gapDp.dp, Alignment.CenterVertically)) {
      Image(painterResource(RoutinePictureRes.pic(c.pic)), null,
          Modifier.weight(1f, fill = false).sizeIn(maxWidth = pictureMax, maxHeight = pictureMax).aspectRatio(1f).scale(picScale),
          alpha = if (done) 0.5f else 1f)
      // 64 sp (PM: readable from 3 m) wherever the words are whole under a picture that is clearly bigger.
      Text(c.label, color = if (done) RoutineColors.Muted else RoutineColors.Text, fontSize = label.sp.sp, lineHeight = label.lineSp.sp,
          fontWeight = FontWeight.SemiBold, letterSpacing = (label.sp * RoutineTakeoverLayout.LABEL_SPACING_EM).sp, textAlign = TextAlign.Center,
          maxLines = label.maxLines, overflow = TextOverflow.Ellipsis)
    }
    Box(Modifier.align(Alignment.TopEnd).padding(grid.checkPadDp.dp).size(grid.checkDp.dp).scale(pop.value).clip(CircleShape)
        .background(if (done) RoutineColors.Green else RoutineColors.Card)
        .border(5.dp, if (done) RoutineColors.Green else RoutineColors.Border, CircleShape), contentAlignment = Alignment.Center) {
      if (done) Text("✓", color = RoutineColors.OnGreen, fontSize = grid.checkMarkSp.sp, fontWeight = FontWeight.Bold)
    }
  }
}

@Composable
private fun Footer(r: Routine, ticked: List<String>, preview: Boolean, upright: Boolean, hint: String?,
    onHoldClose: () -> Unit, onEndPreview: () -> Unit, onHint: (String?) -> Unit) {
  LaunchedEffect(hint) { if (hint != null && hint != HOLDING) { delay(HINT_MS); onHint(null) } }
  val done = "${r.cards.count { it.id in ticked }} of ${r.cards.size} done"
  Row(Modifier.fillMaxWidth().heightIn(min = RoutineTakeoverLayout.FOOTER_DP.dp), verticalAlignment = Alignment.CenterVertically) {
    // Upright the count stands under the dots: eight dots, the count and the close button don't fit on one line.
    if (upright) Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Pips(r, ticked) }
      Text(done, color = RoutineColors.Muted, fontSize = 30.sp, lineHeight = 36.sp, maxLines = 1)
    } else Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
      Pips(r, ticked)
      Spacer(Modifier.width(14.dp))
      Text(done, color = RoutineColors.Muted, fontSize = 30.sp)
    }
    if (!upright) hint?.let { HintBubble(it, Modifier.padding(end = 16.dp)) }
    if (preview) PillButton("✕  End preview", onEndPreview)
    else HoldToClose(onHoldClose, onHint)
    // Portal firmware floats its bug-report pill (BugnubPillViewService) in the bottom-right
    // corner over every app; keep the close controls clear of it so they stay pressable.
    Spacer(Modifier.width(FIRMWARE_PILL_CLEARANCE))
  }
}

/** One dot per card, green once it is ticked. */
@Composable
private fun Pips(r: Routine, ticked: List<String>) {
  r.cards.forEach { c ->
    val on = c.id in ticked
    Box(Modifier.size(30.dp).clip(CircleShape).background(if (on) RoutineColors.Green else RoutineColors.Raised)
        .border(3.dp, if (on) RoutineColors.Green else RoutineColors.Border, CircleShape))
  }
}

@Composable
private fun HintBubble(hint: String, modifier: Modifier) {
  Text(if (hint == HOLDING) "Keep holding to close it for today" else hint, color = RoutineColors.Text, fontSize = 26.sp,
      modifier = modifier.clip(RoundedCornerShape(22.dp)).background(RoutineColors.Sheet)
          .border(1.dp, RoutineColors.Border, RoundedCornerShape(22.dp)).padding(horizontal = 24.dp, vertical = 16.dp))
}

private val FIRMWARE_PILL_CLEARANCE = 64.dp

private const val HOLDING = "\u0000holding"

@Composable
private fun PillButton(label: String, onClick: () -> Unit) {
  Box(Modifier.heightIn(min = 92.dp).clip(RoundedCornerShape(46.dp)).background(RoutineColors.Raised)
      .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 34.dp), contentAlignment = Alignment.Center) {
    Text(label, color = RoutineColors.Text, fontSize = 26.sp)
  }
}

/** Press and hold 1.5 s with a filling ring; a short tap only shows "Press and hold to close". */
@Composable
private fun HoldToClose(onClose: () -> Unit, onHint: (String?) -> Unit) {
  val close by rememberUpdatedState(onClose)
  val progress = remember { Animatable(0f) }
  val scope = rememberCoroutineScope()
  val pressing = progress.value > 0f
  Row(Modifier.heightIn(min = 92.dp).clip(RoundedCornerShape(46.dp))
      .background(if (pressing) RoutineColors.Selected else RoutineColors.Raised)
      .semantics { contentDescription = "Press and hold to close the routine for today" }
      .pointerInput(Unit) {
        detectTapGestures(onPress = {
          onHint(HOLDING)
          val job = scope.launch {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(HOLD_MS, easing = LinearEasing))
            close()
          }
          val released = tryAwaitRelease()
          if (job.isActive && released) { job.cancel(); onHint("Press and hold to close") } else { job.cancel(); onHint(null) }
          progress.snapTo(0f)
        })
      }.padding(start = 14.dp, end = 32.dp),
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
    Box(Modifier.size(66.dp), contentAlignment = Alignment.Center) {
      Canvas(Modifier.fillMaxSize()) {
        val stroke = 5.dp.toPx()
        drawCircle(RoutineColors.Border, radius = size.minDimension / 2 - stroke, style = Stroke(stroke))
        if (progress.value > 0f) drawArc(RoutineColors.Text, -90f, 360f * progress.value, false,
            topLeft = Offset(stroke, stroke), size = androidx.compose.ui.geometry.Size(size.width - 2 * stroke, size.height - 2 * stroke),
            style = Stroke(stroke, cap = StrokeCap.Round))
      }
      Text("✕", color = RoutineColors.Text, fontSize = 26.sp)
    }
    Text("Hold to close", color = if (pressing) RoutineColors.Text else RoutineColors.Muted, fontSize = 26.sp)
  }
}

@Composable
private fun ChimeBubble(text: String, quiet: Boolean, modifier: Modifier) {
  Text(if (quiet) "Quiet hours, no chime" else "Chime: “$text”", color = RoutineColors.Text, fontSize = 28.sp,
      modifier = modifier.clip(RoundedCornerShape(40.dp)).background(RoutineColors.Sheet)
          .border(1.dp, RoutineColors.Border, RoundedCornerShape(40.dp)).padding(horizontal = 34.dp, vertical = 20.dp))
}

@Composable
private fun KidCheer(r: Routine, run: RoutineRun, kidId: String, kids: List<RoutineKid>) {
  val k = kidOf(kids, kidId)
  val next = RoutineRunLogic.nextKid(r, run, kidId).takeIf { it != kidId }?.let { kidOf(kids, it).name }
  Box(Modifier.fillMaxSize().background(RoutineColors.Bg.copy(alpha = 0.7f)), contentAlignment = Alignment.Center) {
    RoutineConfetti(36)
    Row(Modifier.clip(RoundedCornerShape(40.dp)).background(RoutineColors.Sheet).padding(48.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(32.dp)) {
      Image(painterResource(RoutinePictureRes.avatar(k.avatar)), null, Modifier.size(140.dp))
      Column {
        Text("${k.name} is done!", color = RoutineColors.Text, fontSize = 64.sp, fontWeight = FontWeight.Bold)
        if (next != null) Text("$next’s cards are next", color = RoutineColors.Muted, fontSize = 32.sp)
      }
    }
  }
}
