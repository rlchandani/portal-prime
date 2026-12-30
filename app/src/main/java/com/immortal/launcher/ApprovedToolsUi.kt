/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.BorderStroke
import com.immortal.launcher.ui.theme.ProvideHearthpaneTouchTargets
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.immortal.launcher.ui.theme.ApprovedDarkPalette
import com.immortal.launcher.ui.theme.LocalApprovedPalette

internal val ApprovedToolsPalette = ApprovedDarkPalette.copy(
    error = Color(0xFFE6B5BA))

@Composable
internal fun toolsTint(tool: ApprovedTool): Color =
    if (LocalApprovedPalette.current.dark) Color(tool.tint) else when (tool.tint) {
        0xFFEEC184L -> Color(0xFF99610F)
        0xFFA9C9F5L -> Color(0xFF176ABB)
        0xFFB4DCD0L -> Color(0xFF28735A)
        0xFFC4B6E7L -> Color(0xFF74529D)
        else -> Color(0xFF856121)
    }

@Composable
internal fun ToolsGlyph(name: String, tint: Color, modifier: Modifier = Modifier) {
    when (name) {
        "cameraLens" -> Icon(painterResource(R.drawable.tools_camera), null, modifier, tint)
        "book" -> Icon(painterResource(R.drawable.tools_book), null, modifier, tint)
        else -> ApprovedIcon(name, modifier, tint)
    }
}

@Composable
internal fun ToolsPanel(
    title: String, modifier: Modifier = Modifier,
    /** True for a panel given a height by its parent (a weighted panel in [ToolsTwoPane] fill mode):
     *  its column then spans that height, so content can sit at the bottom with a weighted spacer. */
    fill: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val p = LocalApprovedPalette.current
    val fills = fill && LocalToolsPaneFills.current
    Surface(color = p.surface, shape = RoundedCornerShape(24.dp),
        border = BorderStroke(1.dp, p.divider), modifier = modifier.fillMaxWidth()) {
        Column((if (fills) Modifier.fillMaxSize() else Modifier).padding(32.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Text(title, color = p.text, fontSize = 30.sp, lineHeight = 39.sp,
                fontWeight = FontWeight.Medium)
            content()
        }
    }
}

/** True only inside [ToolsTwoPane]'s bounded fill layout, the one place a vertical weight is safe. */
internal val LocalToolsPaneFills = staticCompositionLocalOf { false }

/**
 * `weight(1f)` in fill mode and nothing otherwise: in the scrolling fallback the column is
 * vertically unbounded, where a weight would measure a panel or spacer at zero height.
 */
@Composable
@ReadOnlyComposable
internal fun ColumnScope.toolsFillWeight(): Modifier =
    if (LocalToolsPaneFills.current) Modifier.weight(1f) else Modifier

/** One bounded scroll owner, with a vertical fallback for enlarged text/narrow displays. */
@Composable
internal fun ToolsTwoPane(
    left: @Composable ColumnScope.() -> Unit,
    right: @Composable ColumnScope.() -> Unit,
) = ToolsTwoPane(fill = false, left = left, right = right)

/**
 * Owner-approved 2026-12-04: panels use the full height instead of leaving the lower half empty.
 * With [fill] and room for it, the two columns span the pane without scrolling, so a caller's last
 * panel in each column can take `Modifier.weight(1f)` and `fill = true`. Enlarged text or a short
 * window keeps the scrolling layout.
 */
@Composable
internal fun ToolsTwoPane(
    fill: Boolean,
    left: @Composable ColumnScope.() -> Unit,
    right: @Composable ColumnScope.() -> Unit,
) {
    val scale = LocalConfiguration.current.fontScale
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scroll = rememberScrollState()
        if (fill && maxWidth >= (900 * scale).dp && maxHeight >= TOOLS_FILL_MIN_HEIGHT && scale <= TOOLS_FILL_MAX_FONT_SCALE) {
            CompositionLocalProvider(LocalToolsPaneFills provides true) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    Column(Modifier.weight(1.3f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(24.dp), content = left)
                    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(24.dp), content = right)
                }
            }
        } else if (maxWidth < (900 * scale).dp) {
            Column(Modifier.fillMaxSize().verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(24.dp)) { left(); right() }
        } else {
            Row(Modifier.fillMaxSize().verticalScroll(scroll),
                horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                Column(Modifier.weight(1.3f), verticalArrangement = Arrangement.spacedBy(24.dp), content = left)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(24.dp), content = right)
            }
        }
    }
}

@Composable
internal fun ToolsText(text: String, secondary: Boolean = false, modifier: Modifier = Modifier) {
    val p = LocalApprovedPalette.current
    Text(text, color = if (secondary) p.secondary else p.text,
        fontSize = if (secondary) 22.sp else 26.sp,
        lineHeight = if (secondary) 32.sp else 35.sp, modifier = modifier)
}

@Composable
internal fun ToolsButton(
    label: String, primary: Boolean = false, enabled: Boolean = true,
    destructive: Boolean = false, modifier: Modifier = Modifier,
    /** A small coloured dot before the label (the red record dot of Leave a note). */
    leadingDot: Color? = null,
    labelSize: androidx.compose.ui.unit.TextUnit = 24.sp,
    onClick: () -> Unit,
) {
    val p = LocalApprovedPalette.current
    val shape = RoundedCornerShape(16.dp)
    // Owner-approved 2026-12-04: an unavailable action stays readable as an outline, not a faded fill.
    Box(modifier.heightIn(min = 68.dp).clip(shape)
        .background(if (primary && enabled) p.accent else if (enabled) p.surface2 else Color.Transparent)
        .then(if (enabled) Modifier else Modifier.border(1.dp, p.divider, shape))
        .tvFocusable(shape, focusScale = 1f,
            ringColor = if (primary && enabled) {
                if (p.dark) Color(0xFF182C39) else Color.White
            } else p.accent,
            enabled = enabled, onClick = onClick)
        .padding(horizontal = 24.dp, vertical = 16.dp), contentAlignment = Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (leadingDot != null && enabled) Box(Modifier.size(14.dp).clip(CircleShape).background(leadingDot))
            Text(label, color = when {
                !enabled -> p.secondary.copy(alpha = .75f)
                destructive -> p.error
                primary -> if (p.dark) Color(0xFF182C39) else Color.White
                else -> p.text
            }, fontSize = labelSize, lineHeight = labelSize * 1.33f, fontWeight = FontWeight.Medium)
        }
    }
}

/** The height of a [ToolsField]'s typed line, and the space above and below it. */
internal val TOOLS_FIELD_LINE = 36.sp
internal val TOOLS_FIELD_PADDING = 16.dp

@Composable
internal fun ToolsField(
    label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier,
    numeric: Boolean = false, multiline: Boolean = false, integer: Boolean = false,
    enabled: Boolean = true,
    placeholder: String? = null,
    /** Multiline only: grow the box into the height [modifier] gives (bounded fill mode only). */
    fillHeight: Boolean = false,
    /** Dots for the password in it, and a "Show password" that ends when the page is left. */
    cameraAddress: Boolean = false,
) {
    val password = if (cameraAddress) rememberCameraPasswordShown(value) else null
    val p = LocalApprovedPalette.current
    val grow = fillHeight && multiline
    val focus = LocalFocusManager.current
    val doneEndsTyping = LocalDoneEndsTyping.current
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ToolsText(label, secondary = true)
        Surface(color = p.background, shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, p.divider), modifier = if (grow) Modifier.weight(1f) else Modifier) {
            CameraAddressTextField(value, onChange, password, singleLine = !multiline, enabled = enabled,
                decorationBox = { inner ->
                    Box {
                        if (value.isEmpty() && placeholder != null)
                            Text(placeholder, color = p.secondary.copy(alpha = .7f), fontSize = 26.sp, lineHeight = 36.sp)
                        inner()
                    }
                },
                textStyle = TextStyle(color = p.text, fontSize = 26.sp, lineHeight = TOOLS_FIELD_LINE),
                cursorBrush = SolidColor(p.accent),
                keyboardOptions = KeyboardOptions(keyboardType =
                    if (cameraAddress) KeyboardType.Password else if (integer) KeyboardType.Number
                    else if (numeric) KeyboardType.Decimal else KeyboardType.Text),
                visualTransformation = VisualTransformation.None,
                keyboardActions = if (doneEndsTyping) KeyboardActions(onDone = { focus.clearFocus() })
                    else KeyboardActions.Default,
                modifier = Modifier.fillMaxWidth()
                    .then(if (grow) Modifier.fillMaxHeight().heightIn(min = 200.dp)
                        else Modifier.heightIn(min = if (multiline) 200.dp else 68.dp, max = if (multiline) 360.dp else 120.dp))
                    .semantics { contentDescription = label }
                    .padding(horizontal = 20.dp, vertical = TOOLS_FIELD_PADDING))
        }
        if (password != null) ToolsButton(if (password.shown) "Hide password" else "Show password",
            enabled = enabled && CameraAddress.hasSecret(value), onClick = password::toggle)
    }
}

/**
 * Fixed header/actions and bounded form body. [aboveKeyboard] keeps Save/Cancel reachable while something is typed, also
 * where a hidden status bar stops the keyboard's inset ([KeyboardCard]).
 */
@Composable
internal fun ToolsSheet(
    title: String, onDismiss: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    aboveKeyboard: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val active = LocalApprovedLauncherPageActive.current
    val dismiss by rememberUpdatedState(onDismiss)
    LaunchedEffect(active) { if (!active) dismiss() }
    if (!active) return
    val p = LocalApprovedPalette.current
    val cfg = LocalConfiguration.current
    val card = remember { KeyboardCard() }
    val typing = card.typing
    // The card's own 24 dp edge, above and below, is part of its window.
    val maxHeight = if (typing) KeyboardCard.maxDp(cfg.screenHeightDp) - 48 else cfg.screenHeightDp - 100
    Dialog(onDismissRequest = { card.back(onDismiss) }, properties = DialogProperties(
        usePlatformDefaultWidth = false, dismissOnClickOutside = false)) { ProvideHearthpaneTouchTargets {
        if (aboveKeyboard) card.Place()
        Surface(color = p.surface, shape = RoundedCornerShape(28.dp),
            border = BorderStroke(1.dp, p.divider),
            modifier = Modifier.padding(24.dp).imePadding().widthIn(max = 880.dp)
                .fillMaxWidth().heightIn(max = maxHeight.dp)) {
            Column {
                // The field and the buttons need the room more than the title does.
                if (!typing) Row(Modifier.fillMaxWidth().padding(32.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, color = p.text, fontSize = 32.sp, lineHeight = 42.sp,
                        fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Box(Modifier.size(68.dp).clip(RoundedCornerShape(16.dp)).background(p.surface2)
                        .tvFocusable(RoundedCornerShape(16.dp), focusScale = 1f,
                            ringColor = p.accent, onClick = onDismiss)
                        .semantics { contentDescription = "Close $title" },
                        contentAlignment = Alignment.Center) {
                        ApprovedAppsGlyph("x", p.secondary, 28.dp)
                    }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(p.divider))
                CompositionLocalProvider(LocalDoneEndsTyping provides aboveKeyboard) {
                    Column(Modifier.weight(1f, fill = false).fillMaxWidth()
                        .then(if (aboveKeyboard) card.watching() else Modifier)
                        .verticalScroll(rememberScrollState()).padding(if (typing) 16.dp else 32.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp), content = content)
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(p.divider))
                if (currentLayoutClass().compact) {
                    ToolsSheetFlowActions(actions)
                } else {
                    Row(Modifier.fillMaxWidth().padding(24.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.End), content = actions)
                }
            }
        }
    }}
}

/** Compact sheet actions: right-aligned, wrapping to another line instead of squeezing a label. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolsSheetFlowActions(actions: @Composable RowScope.() -> Unit) {
    FlowRow(Modifier.fillMaxWidth().padding(24.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(12.dp)) { actions() }
}

@Composable
internal fun ToolsChoice(title: String, value: String, options: List<String>, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val active = LocalApprovedLauncherPageActive.current
    LaunchedEffect(active) { if (!active) open = false }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ToolsText(title, secondary = true)
        ToolsButton("$value  ›", modifier = Modifier.fillMaxWidth()) { open = true }
    }
    if (open) ToolsSheet(title, { open = false }, actions = {
        ToolsButton("Cancel") { open = false }
    }) {
        // Compact portrait: two choices a row so each label keeps whole words.
        val perRow = if (currentLayoutClass().compactPortrait) 2 else 3
        options.chunked(perRow).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { option ->
                    ToolsButton(option + if (option == value) "  ✓" else "",
                        primary = option == value, modifier = Modifier.weight(1f)) {
                        onSelect(option); open = false
                    }
                }
                repeat(perRow - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
internal fun ToolsStatus(text: String, active: Boolean = false) {
    val p = LocalApprovedPalette.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(9.dp).clip(RoundedCornerShape(5.dp)).background(if (active) p.green else p.secondary))
        ToolsText(text, secondary = true)
    }
}

@Composable
internal fun ToolsConfirm(
    title: String, message: String, confirmLabel: String,
    onDismiss: () -> Unit, onConfirm: () -> Unit,
) {
    ToolsSheet(title, onDismiss, actions = {
        ToolsButton("Cancel", onClick = onDismiss)
        ToolsButton(confirmLabel, destructive = true, onClick = onConfirm)
    }) { ToolsText(message, secondary = true) }
}

/** The least pane height for [ToolsTwoPane] fill mode (the Portal+ workspace is ~860 dp); below it, scroll. */
internal val TOOLS_FILL_MIN_HEIGHT = 640.dp
/** Above this font scale the fill layout could clip text, so [ToolsTwoPane] scrolls instead. */
internal const val TOOLS_FILL_MAX_FONT_SCALE = 1.15f

/** A quiet underlined text action (owner-approved Intercom "Enter an address instead"). */
@Composable
internal fun ToolsLinkText(text: String, onClick: () -> Unit) {
    val p = LocalApprovedPalette.current
    val shape = RoundedCornerShape(8.dp)
    Text(text, color = p.text, fontSize = 22.sp, lineHeight = 32.sp,
        textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline,
        modifier = Modifier.clip(shape).tvFocusable(shape, focusScale = 1f, ringColor = p.accent, onClick = onClick)
            .padding(vertical = 6.dp))
}
