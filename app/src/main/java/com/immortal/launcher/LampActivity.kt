/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Intent
import com.immortal.launcher.ui.theme.ProvideHearthpaneTouchTargets
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.lifecycleScope
import com.immortal.launcher.ui.theme.LocalApprovedPalette
import com.immortal.launcher.ui.theme.PortalPrimeTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val LAMP_PREVIEW = "approved_lamp_preview"

internal data class ApprovedLampState(
    val brightness: Float = .9f, val warmth: Float = .6f, val red: Boolean = false,
)

/** Lamp controls and real panel preview, both as last left ([LampStore]); the window override is released on exit. */
class LampActivity : ComponentActivity() {
    private val lamp by lazy { LampKeep(applicationContext) }
    private var preview = false
    private var panelActive = false
    private var originalBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    private var originallyKeptAwake = false
    /** Null outside the display, and while [LampOffConfig] is off: then nothing here runs. */
    private var offTimer: LampOff? = null
    private var offJob: Job? = null
    private var inFront = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preview = intent.getBooleanExtra(LAMP_PREVIEW, false)
        originalBrightness = window.attributes.screenBrightness
        originallyKeptAwake = window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
        if (preview) {
            lifecycle.addObserver(lamp)
            applyToolsDisplayBars(this)
            if (LampOffConfig.load(this).enabled) offTimer = LampOff(now = { SystemClock.elapsedRealtime() },
                somethingFirst = { LampOffGuard.somethingFirst(this) { RoomLookCover.household.showing() } },
                sleep = { sleepByItself() }, leave = { finishPreview() }, stayLit = { keepScreenOn() },
                minuteMs = LampOffConfig.minuteMs(this))
            savedInstanceState?.let {
                offTimer?.restore(it.getInt(OFF_MINUTES), it.getLong(OFF_END), it.getBoolean(OFF_OVER))
            }
        }
        setContent {
            PortalPrimeTheme(darkTheme = preview) {
                if (preview) LampPreview(lamp.state, onChange = { noteHand(); lamp.change(it) },
                    onChangeFinished = lamp::finishChange, onBack = ::finishPreview,
                    offIn = offTimer?.minutes, onOffIn = { offTimer?.choose(it); followOffTimer() },
                    onSheet = { offTimer?.sheetChanged(); followOffTimer() }, onSlept = { sleptByHand() })
                else SettingsScaffold(title = "Lamp", onBack = { finish() }) {
                    LampControlsContent()
                }
                if (preview) LaunchedEffect(lamp.state.brightness) { applyBrightness() }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (preview) {
            panelActive = true
            applyToolsDisplayBars(this)
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            inFront = true
            offTimer?.shown()
            applyBrightness()
            followOffTimer()
        }
    }

    override fun onPause() {
        inFront = false
        offJob?.cancel()
        // A half-faded window must not darken an alarm or a call that comes over it.
        offTimer?.let { if (!it.timer.over) { it.covered(); applyBrightness() } }
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        offTimer?.timer?.let {
            outState.putInt(OFF_MINUTES, it.minutes)
            outState.putLong(OFF_END, it.endMs)
            outState.putBoolean(OFF_OVER, it.over)
        }
    }

    // Not onUserInteraction: Android calls that too when another screen opens over this one, without a touch.
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        noteHand()
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        noteHand()
        return super.dispatchKeyEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && preview) applyToolsDisplayBars(this)
    }

    override fun onStop() { panelActive = false; restoreWindow(); super.onStop() }
    override fun onDestroy() { panelActive = false; restoreWindow(); super.onDestroy() }

    /** Retain the original direct window brightness behavior and 5% lower bound. */
    private fun applyBrightness() {
        if (!panelActive) return
        val level = (offTimer?.level(lamp.state.brightness) ?: lamp.state.brightness)
            .coerceIn(.05f, 1f)
        if (window.attributes.screenBrightness == level) return // asked twice a second while a card is up
        window.attributes = window.attributes.apply { screenBrightness = level }
    }
    private fun restoreWindow() {
        if (!preview) return
        window.attributes = window.attributes.apply { screenBrightness = originalBrightness }
        letScreenSleep()
    }
    private fun keepScreenOn() = window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    private fun letScreenSleep() {
        if (!originallyKeptAwake) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** From the last minute on, a touch, a key or a changed light gives the full light and the time again. */
    private fun noteHand() {
        if (inFront && offTimer?.touched() == true) {
            keepScreenOn()
            followOffTimer()
        }
    }

    /** Only while the lamp is in front: under another screen it neither fades nor sleeps. */
    private fun followOffTimer() {
        offJob?.cancel()
        val timer = offTimer ?: return
        if (!inFront) return
        offJob = lifecycleScope.launch {
            while (true) {
                val wait = timer.step()
                applyBrightness()
                delay(wait ?: break)
            }
        }
    }

    /** Should the screen stay on all the same, the usual timeout takes over. */
    private fun sleepByItself(): Boolean = ScreenControl.sleep(this).also { if (it) letScreenSleep() }
    private fun sleptByHand() {
        val timer = offTimer ?: return
        timer.slept()
        if (!timer.timer.over) return
        letScreenSleep()
        followOffTimer()
    }

    private fun finishPreview() {
        panelActive = false
        restoreWindow()
        finish()
    }

    private companion object {
        const val OFF_MINUTES = "lamp_off_minutes"
        const val OFF_END = "lamp_off_end"
        const val OFF_OVER = "lamp_off_over"
    }
}

/** Only Preview takes ownership of panel brightness. */
@Composable
internal fun LampControlsContent() {
    val context = LocalContext.current
    val lamp = rememberLampKeep()
    LampSettings(lamp.state, onChange = lamp::change, onChangeFinished = lamp::finishChange, onPreview = {
        context.startActivity(Intent(context, LampActivity::class.java).putExtra(LAMP_PREVIEW, true))
    })
}

internal enum class ApprovedLampControl(val title: String, val min: Int) {
    BRIGHTNESS("Brightness", 5), WARMTH("Warmth", 0),
}

@Composable
private fun LampSettings(
    state: ApprovedLampState, onChange: (ApprovedLampState) -> Unit, onChangeFinished: () -> Unit, onPreview: () -> Unit,
) {
    var editor by remember { mutableStateOf<ApprovedLampControl?>(null) }
    Column {
        SectionLabel("Options")
        Card { LampRows(state, onChange, onChangeFinished, preview = false, onEdit = { editor = it }) }
        Spacer(Modifier.height(34.dp))
        Card {
            Row(Modifier.fillMaxWidth().padding(28.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Preview before choosing.", color = IosSecondary, fontSize = 24.sp, lineHeight = 32.sp)
                ApprovedEditorsButton("Preview", primary = true, onClick = onPreview)
            }
        }
    }
    editor?.let { control ->
        LampControlDialog(control, state, onCancel = { editor = null }) { value ->
            onChange(if (control == ApprovedLampControl.BRIGHTNESS) state.copy(brightness = value)
                else state.copy(warmth = value))
            onChangeFinished()
            editor = null
        }
    }
}

internal fun toolsLampColor(state: ApprovedLampState): Color {
    // Preserve the native warmth computation and solid red night-light output.
    val green = (255 - state.warmth * 60).toInt().coerceIn(0, 255)
    val blue = (255 - state.warmth * 170).toInt().coerceIn(0, 255)
    return if (state.red) Color(0xFFFF0000) else Color(255, green, blue)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LampPreview(
    state: ApprovedLampState, onChange: (ApprovedLampState) -> Unit, onChangeFinished: () -> Unit, onBack: () -> Unit,
    /** The chosen minutes of "Off in"; null leaves the row out. */
    offIn: Int?, onOffIn: (Int) -> Unit, onSheet: () -> Unit, onSlept: () -> Unit,
) {
    // Preview controls stay dark against every lamp color, regardless of settings appearance.
    CompositionLocalProvider(LocalApprovedPalette provides ApprovedToolsPalette) {
        val context = LocalContext.current
        val palette = LocalApprovedPalette.current
        var controls by rememberSaveable { mutableStateOf(true) }
        var editor by rememberSaveable { mutableStateOf<ApprovedLampControl?>(null) }
        BackHandler(onBack = onBack)
        LaunchedEffect(editor) { onSheet() }
        Column(Modifier.fillMaxSize()) {
            ToolsDisplayHeader("‹ Lamp", "Lamp display", onBack) {
                ToolsButton(if (controls) "Hide controls" else "Show controls") { controls = !controls }
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().background(toolsLampColor(state))) {
                if (controls) {
                    val room = (maxHeight - 64.dp).coerceAtLeast(68.dp)
                    // Without "Off in" the panel stays as it was.
                    val fit = if (offIn == null) LampPanelFit.ROOMY else LampPanelFit.of(room.value, LocalDensity.current.fontScale)
                    Surface(color = palette.surface, shape = RoundedCornerShape(24.dp),
                        border = BorderStroke(1.dp, palette.divider),
                        modifier = Modifier.align(Alignment.BottomEnd).padding(horizontal = 40.dp, vertical = 32.dp)
                            .widthIn(max = 560.dp).fillMaxWidth()
                            .heightIn(max = room)) {
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(fit.padding.dp),
                            verticalArrangement = Arrangement.spacedBy(fit.gap.dp)) {
                            ToolsLampSliders(state, onChange, onChangeFinished, onEdit = { editor = it }, inTwoRows = fit.sliderInTwoRows)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                ToolsButton(if (state.red) "Red light: On" else "Red light: Off",
                                    modifier = Modifier.semantics {
                                        contentDescription = "Red night light"
                                        stateDescription = if (state.red) "On" else "Off"
                                    }) { onChange(state.copy(red = !state.red)); onChangeFinished() }
                                ToolsButton("Sleep") { if (ScreenControl.sleep(context)) onSlept() }
                            }
                            if (offIn != null) LampOffRow(offIn, fit.inner, onOffIn)
                        }
                    }
                }
            }
        }
        editor?.let { control ->
            ToolsLampNumberSheet(control, state, onDismiss = { editor = null }) { value ->
                onChange(if (control == ApprovedLampControl.BRIGHTNESS) state.copy(brightness = value)
                    else state.copy(warmth = value))
                onChangeFinished()
                editor = null
            }
        }
    }
}

/** Short choices, so four fit beside each other; they wrap where the panel is narrower or the text larger. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LampOffRow(minutes: Int, gap: Int, onChoose: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap.dp)) {
        ToolsText("Off in", secondary = true)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            LampOffTimer.CHOICES.forEach { choice ->
                val label = when (choice) {
                    LampOffTimer.NEVER -> "Never"
                    LampOffTimer.CHOICES.last() -> "$choice min"
                    else -> "$choice"
                }
                ToolsButton(label, primary = choice == minutes, modifier = Modifier.semantics {
                    contentDescription = if (choice == LampOffTimer.NEVER) "Lamp off: never" else "Lamp off in $choice minutes"
                    selected = choice == minutes
                }) { onChoose(choice) }
            }
        }
    }
}

@Composable
private fun LampRows(
    state: ApprovedLampState, onChange: (ApprovedLampState) -> Unit, onChangeFinished: () -> Unit,
    preview: Boolean, onEdit: (ApprovedLampControl) -> Unit,
) {
    LampSliderRow("Brightness", state.brightness, .05f..1f, preview,
        onEdit = { onEdit(ApprovedLampControl.BRIGHTNESS) }, onChange = { onChange(state.copy(brightness = it)) },
        onChangeFinished = onChangeFinished)
    Divider()
    if (!state.red) {
        LampSliderRow("Warmth", state.warmth, 0f..1f, preview,
            onEdit = { onEdit(ApprovedLampControl.WARMTH) }, onChange = { onChange(state.copy(warmth = it)) },
            onChangeFinished = onChangeFinished)
        Divider()
    }
    Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 100.dp)
        .tvFocusableRow(focusFill = IosFocusTint) { onChange(state.copy(red = !state.red)); onChangeFinished() }
        .padding(horizontal = 28.dp, vertical = 22.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Red night light", color = if (preview) Color.White else IosLabel,
            fontSize = 26.sp, lineHeight = 34.sp, modifier = Modifier.weight(1f))
        ApprovedSettingsSwitch(state.red)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LampSliderRow(
    label: String, value: Float, range: ClosedFloatingPointRange<Float>, preview: Boolean,
    onEdit: () -> Unit, onChange: (Float) -> Unit, onChangeFinished: () -> Unit,
) {
    val palette = LocalApprovedPalette.current
    FinishLampChangeOnLeave(onChangeFinished)
    Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 100.dp)
        .tvFocusableRow(focusFill = palette.selected, onClick = onEdit)
        .padding(horizontal = 28.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        Text(label, color = if (preview) Color.White else palette.text,
            fontSize = 26.sp, lineHeight = 34.sp, modifier = Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Slider(value = value, onValueChange = onChange, onValueChangeFinished = onChangeFinished, valueRange = range,
                modifier = Modifier.width(300.dp).height(68.dp).semantics { contentDescription = label },
                thumb = { Box(Modifier.size(16.dp).background(palette.accent, CircleShape)) },
                track = {
                    Canvas(Modifier.fillMaxWidth().height(6.dp)) {
                        val fraction = ((value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
                        drawRoundRect(palette.divider, cornerRadius = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()))
                        drawRoundRect(palette.accent, size = Size(size.width * fraction, size.height),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()))
                    }
                })
            Text("${(value * 100).roundToInt()}%", color = if (preview) Color(0xFFE9EDF3) else palette.secondary,
                fontSize = 24.sp, lineHeight = 32.sp, softWrap = false, modifier = Modifier.widthIn(min = 72.dp))
        }
    }
}

/** Reviewed 900 dp numeric popup; draft changes affect the lamp only after Save. */
@Composable
private fun LampControlDialog(
    control: ApprovedLampControl, state: ApprovedLampState, onCancel: () -> Unit, onSave: (Float) -> Unit,
) {
    val palette = LocalApprovedPalette.current
    var draft by remember(control) { mutableStateOf(((if (control == ApprovedLampControl.BRIGHTNESS)
        state.brightness else state.warmth) * 100).roundToInt().toString()) }
    var error by remember { mutableStateOf<String?>(null) }
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) { ProvideHearthpaneTouchTargets {
        val compact = currentLayoutClass().compact
        // Compact: a side margin at 800 dp and a height cap for the 740 dp landscape window.
        val frame = if (compact) compactDialogFrame(maxWidthDp = 900, maxHeightDp = 1100)
            else Modifier.widthIn(max = 900.dp).fillMaxWidth().heightIn(max = 1100.dp)
        Surface(color = palette.surface, shape = RoundedCornerShape(28.dp),
            border = BorderStroke(1.dp, palette.divider),
            modifier = frame) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(if (compact) 30.dp else 38.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(control.title, color = palette.text, fontSize = 34.sp, lineHeight = 44.sp,
                        fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Box(Modifier.size(68.dp).background(palette.surface2, CircleShape)
                        .tvFocusable(CircleShape, focusScale = 1f, ringColor = palette.accent, onClick = onCancel)
                        .semantics { contentDescription = "Close dialog" }, contentAlignment = Alignment.Center) {
                        ApprovedIcon("x", tint = palette.text, modifier = Modifier.size(30.dp))
                    }
                }
                Spacer(Modifier.height(25.dp))
                Text(control.title, color = palette.secondary, fontSize = 24.sp, lineHeight = 32.sp)
                Spacer(Modifier.height(12.dp))
                Surface(color = palette.background, shape = RoundedCornerShape(15.dp),
                    border = BorderStroke(1.dp, palette.divider)) {
                    BasicTextField(draft, { draft = it.replace("\n", ""); error = null }, singleLine = true,
                        textStyle = TextStyle(color = palette.text, fontSize = 26.sp, lineHeight = 36.sp),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        cursorBrush = SolidColor(palette.accent),
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 78.dp)
                            .semantics { contentDescription = control.title }
                            .padding(horizontal = 23.dp, vertical = 20.dp))
                }
                Row(Modifier.padding(top = 26.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    ApprovedEditorsButton("−") {
                        draft = stepSettingNumber(draft.toIntOrNull() ?: control.min, -1, control.min, 100, wrap = false).toString(); error = null
                    }
                    ApprovedEditorsButton("+") {
                        draft = stepSettingNumber(draft.toIntOrNull() ?: control.min, 1, control.min, 100, wrap = false).toString(); error = null
                    }
                }
                Text(error.orEmpty(), color = palette.error, fontSize = 23.sp, lineHeight = 34.sp,
                    modifier = Modifier.padding(top = 10.dp))
                Row(Modifier.fillMaxWidth().padding(top = 28.dp), horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.End)) {
                    ApprovedEditorsButton("Cancel", onClick = onCancel)
                    ApprovedEditorsButton("Save", primary = true) {
                        val value = draft.toIntOrNull()
                        if (value == null || value !in control.min..100) error = "Enter a value from ${control.min} to 100."
                        else onSave(value / 100f)
                    }
                }
            }
        }
    }}
}
