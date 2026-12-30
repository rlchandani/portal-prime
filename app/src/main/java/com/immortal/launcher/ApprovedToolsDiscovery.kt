/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import com.immortal.launcher.ui.theme.LocalApprovedPalette
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle

/** Revisit is a memory lookup; explicit refresh still uses each source's native cache policy. */
/** Written on the main thread, read by the library summaries on IO: volatile for visibility. */
internal object ToolsDiscoveryCache {
    @Volatile var passes: List<IssPasses.Pass>? = null
    @Volatile var passesAt = 0L
    @Volatile var aurora: Aurora.Status? = null
    @Volatile var auroraAt = 0L

    /** Both answers are for one location: a new weather location starts over. */
    fun clear() {
        passes = null
        passesAt = 0L
        aurora = null
        auroraAt = 0L
    }
}

@Composable
internal fun ToolsIssContent() {
    val context = LocalContext.current.applicationContext
    val active = LocalApprovedLauncherPageActive.current
    val place = Weather.placeRevision
    var passes by remember(place) { mutableStateOf(ToolsDiscoveryCache.passes) }
    var foregroundAt by remember { mutableStateOf(System.currentTimeMillis()) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf(ToolsDiscoveryCache.passes?.let {
        issPredictionMessage(IssPasses.Prediction(it))
    }) }
    var revision by remember { mutableStateOf(0) }
    val refreshGate = remember { ToolsRefreshGate() }
    LaunchedEffect(active, revision, place) {
        if (!active) return@LaunchedEffect
        foregroundAt = System.currentTimeMillis()
        val remaining = passes?.filter { it.endMillis > foregroundAt }
        passes = remaining
        val cached = ToolsDiscoveryCache.passes
        if (!refreshGate.isPending(revision) && cached != null &&
            (cached.isEmpty() || !remaining.isNullOrEmpty()) &&
            foregroundAt - ToolsDiscoveryCache.passesAt < 30 * 60_000L) {
            message = issPredictionMessage(IssPasses.Prediction(remaining.orEmpty()))
            ToolsDiscoveryDiagnostics.cacheHit("iss")
            return@LaunchedEffect
        }
        loading = true
        message = null
        var usable = false
        ToolsDiscoveryDiagnostics.started("iss")
        try {
            val result = ToolsWork.load { IssPasses.predictStatus(context, max = ISS_LIST_PASSES) }
            foregroundAt = System.currentTimeMillis()
            val predicted = result.passes.filter { it.endMillis > foregroundAt }
            passes = passes?.filter { it.endMillis > foregroundAt }
            message = issPredictionMessage(IssPasses.Prediction(predicted, result.problem))
            if (result.problem == null) {
                passes = predicted
                usable = predicted.isNotEmpty()
                ToolsDiscoveryCache.passes = predicted
                ToolsDiscoveryCache.passesAt = foregroundAt
                refreshGate.completed(revision)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            foregroundAt = System.currentTimeMillis()
            passes = passes?.filter { it.endMillis > foregroundAt }
            message = issPredictionMessage(IssPasses.Prediction(
                emptyList(), IssPasses.PredictionProblem.CALCULATION))
        } finally { ToolsDiscoveryDiagnostics.finished("iss", usable); loading = false }
    }
    ToolsIssPanel(passes, foregroundAt, loading, message) { revision++ }
}

/** Room for a day and a half of passes; the scan span is fixed, so this costs no extra orbit work. */
private const val ISS_LIST_PASSES = 12

/** A visible pass reads bright with a chip; the best is outlined; passes you can't see recede. */
@Composable
private fun IssPassRow(pass: IssPasses.Pass, best: Boolean, use24: Boolean) {
    val p = LocalApprovedPalette.current
    val shape = RoundedCornerShape(18.dp)
    Row(Modifier.fillMaxWidth().clip(shape)
        .then(if (best) Modifier.background(p.surface2).border(1.dp, p.divider, shape) else Modifier)
        .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(IssPasses.timeLabel(pass.startMillis, use24), color = if (pass.visible) p.text else p.secondary,
                fontSize = 25.sp, lineHeight = 33.sp, fontWeight = if (pass.visible) FontWeight.Medium else FontWeight.Normal)
            Text("${pass.startDir} → ${pass.endDir} · peak ${pass.maxElevationDeg}°", color = p.secondary,
                fontSize = 21.sp, lineHeight = 28.sp)
        }
        if (pass.visible) Row(Modifier.clip(RoundedCornerShape(50)).background(p.surface).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(9.dp).clip(CircleShape).background(p.green))
            Text(if (best) "Best · visible" else "Visible", color = p.text, fontSize = 20.sp, lineHeight = 26.sp)
        } else Text("Not visible", color = p.secondary.copy(alpha = .7f), fontSize = 20.sp, lineHeight = 26.sp)
    }
}

@Composable
internal fun ToolsIssPanel(
    passes: List<IssPasses.Pass>?,
    foregroundAt: Long,
    loading: Boolean,
    message: String?,
    onRefresh: () -> Unit,
) {
    val owner = LocalLifecycleOwner.current
    val active = LocalApprovedLauncherPageActive.current
    val use24 = rememberUse24HourClock()
    var presentedAt by remember { mutableStateOf(foregroundAt) }
    // Advance display time at pass ends, never by rerunning the orbital prediction.
    LaunchedEffect(owner, active, passes, foregroundAt) {
        if (!active) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val now = System.currentTimeMillis()
                presentedAt = now
                val deadline = passes.orEmpty().asSequence().map { it.endMillis }
                    .filter { it > now }.minOrNull() ?: return@repeatOnLifecycle
                delay((deadline - now).coerceAtLeast(1L))
            }
        }
    }
    val upcoming = passes.orEmpty().filter { it.endMillis > presentedAt }
    val emptyMessage = if (loading) "Finding passes…" else message ?:
        if (!passes.isNullOrEmpty())
            "These predictions have ended. Refresh passes for the next viewing times."
        else "No upcoming passes."
    val best = IssBestPass.best(upcoming, presentedAt)
    val next = IssBestPass.lead(upcoming, presentedAt)
    ToolsTwoPane(fill = true, left = {
        ToolsPanel(if (best != null) "Best tonight" else "Next pass") {
            if (next == null) ToolsText(emptyMessage, true)
            else {
                Text(IssPasses.timeLabel(next.startMillis, use24), color = IosLabel, fontSize = 72.sp,
                    lineHeight = 84.sp, fontWeight = FontWeight.Medium)
                ToolsText("Rises ${next.startDir} · peak ${next.maxElevationDeg}° · sets ${next.endDir}")
                ToolsStatus(if (next.visible) "Visible after dark · about ${IssBestPass.minutesOverhead(next)} min overhead"
                    else "Above the horizon; not visible to the eye", next.visible)
            }
            ToolsButton(if (loading) "Finding passes…" else "Refresh passes", enabled = !loading) { onRefresh() }
            if (next != null && message != null) ToolsText(message!!, true)
        }
        ToolsPanel("Before you head outside", toolsFillWeight(), fill = true) {
            ToolsText("Times are local. Look toward the listed direction with a clear horizon, away from bright lights.", true)
            ToolsText("Only passes after dark are visible: the station shines in sunlight against a dark sky.", true)
            Spacer(toolsFillWeight())
            ToolsText("Orbit prediction uses the latest available ISS data and the location used by Weather.", true)
        }
    }, right = {
        ToolsPanel("Upcoming passes", toolsFillWeight(), fill = true) {
            if (upcoming.isEmpty()) ToolsText(emptyMessage, true)
            val list = if (LocalToolsPaneFills.current) toolsFillWeight().verticalScroll(rememberScrollState()) else Modifier
            Column(list.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                upcoming.forEach { pass -> IssPassRow(pass, best = pass == best, use24 = use24) }
            }
        }
    })
}

@Composable
internal fun ToolsAuroraContent() {
    val context = LocalContext.current.applicationContext
    val active = LocalApprovedLauncherPageActive.current
    val place = Weather.placeRevision
    var outlook by remember(place) { mutableStateOf(ToolsDiscoveryCache.aurora) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var revision by remember { mutableStateOf(0) }
    val refreshGate = remember { ToolsRefreshGate() }
    LaunchedEffect(active, revision, place) {
        if (!active) return@LaunchedEffect
        if (!refreshGate.isPending(revision) && outlook != null && System.currentTimeMillis() - ToolsDiscoveryCache.auroraAt < 15 * 60_000L) {
            ToolsDiscoveryDiagnostics.cacheHit("aurora")
            return@LaunchedEffect
        }
        loading = true
        message = null
        var usable = false
        ToolsDiscoveryDiagnostics.started("aurora")
        try {
            val result = ToolsWork.load { Aurora.status(context) }
            if (result == null) message = "The outlook couldn’t be updated. Check your connection and weather location, then try again."
            else {
                usable = true
                outlook = result
                ToolsDiscoveryCache.aurora = result
                ToolsDiscoveryCache.auroraAt = System.currentTimeMillis()
                refreshGate.completed(revision)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { message = "The outlook couldn’t be updated. Please try again." }
        finally { ToolsDiscoveryDiagnostics.finished("aurora", usable); loading = false }
    }
    val current = outlook
    ToolsTwoPane(left = {
        ToolsPanel("Tonight’s outlook") {
            Text(current?.headline ?: if (loading) "Checking the K-index…" else "Outlook unavailable",
                color = IosLabel, fontSize = 38.sp, lineHeight = 48.sp, fontWeight = FontWeight.Medium)
            ToolsText(current?.detail ?: "Check the forecast for your location.", true)
            if (message != null) ToolsText(message!!, true)
            ToolsButton(if (loading) "Checking outlook…" else "Refresh outlook", enabled = !loading) { revision++ }
        }
    }, right = {
        ToolsPanel("Conditions") {
            ToolsMetric("Kp now", current?.let { Aurora.fmtKp(it.kpNow) } ?: "—")
            ToolsMetric("Next 24 h peak", current?.let { Aurora.fmtKp(it.kpForecast) } ?: "—")
            ToolsMetric("Look toward", current?.let { if (it.lookToward == "N") "North" else "South" } ?: "—")
            ToolsText("Best after dark, away from city lights, with a clear horizon. Source: NOAA SWPC.", true)
        }
    })
}

@Composable
internal fun ToolsMetric(label: String, value: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 70.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        ToolsText(label, true, Modifier.weight(1f))
        ToolsText(value)
    }
}
