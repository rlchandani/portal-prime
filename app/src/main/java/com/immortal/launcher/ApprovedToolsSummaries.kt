/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException

/**
 * The live second line of each Tools library card (owner-approved 2026-12-04: the live state
 * replaces the static tagline). Read-only and cheap: saved state, in-memory caches and the call
 * roster only, never the network or an orbit calculation; the retained Tools host loads it on IO.
 */
internal object ApprovedToolsSummaries {
    fun load(context: Context, nowMillis: Long = System.currentTimeMillis()): Map<String, String> =
        mapOf(
            "alarm" to summary {
                val alarm = AlarmConfig.load(context)
                if (!alarm.enabled) "Off" else String.format(Locale.getDefault(), "%02d:%02d · %s",
                    alarm.hour, alarm.minute, if (alarm.days.isEmpty()) "Once" else "Repeating")
            },
            "timers" to summary {
                val running = TimerConfig.load(context).map { it.endAtMillis }.filter { it > nowMillis }
                ToolsSummaryText.timers(running.size, running.minOrNull(), nowMillis)
            },
            "reminders" to summary {
                val open = ReminderStore.current(context).reminders.values.filter { !it.done && !it.deleted }
                ToolsSummaryText.reminders(open.map { it.dueMs }, nowMillis)
            },
            "countdowns" to summary {
                val today = Calendar.getInstance().apply { timeInMillis = nowMillis }
                val next = CountdownConfig.load(context).mapNotNull { e ->
                    CountdownDates.daysUntil(e.month, e.day, e.year, today)?.let { e.label to it }
                }.filter { it.second >= 0 }.minByOrNull { it.second }
                ToolsSummaryText.countdown(next?.first, next?.second)
            },
            "converter" to summary { "Units and currencies" },
            "lamp" to summary { ToolsSummaryText.lamp(ApprovedLampState()) },
            "camera" to summary { ToolsSummaryText.cameras(CameraConfig.load(context).size) },
            "notes" to summary {
                if (NotesConfig.loadText(context).isBlank() && !NotesConfig.hasAudioNote(context)) "Nothing waiting" else "A note is waiting"
            },
            "intercom" to summary {
                ToolsSummaryText.portalsNearby(CallingStore.peers.value.count {
                    CallPolicy.presence(it, nowMillis) != CallPresence.OFFLINE
                })
            },
            "guests" to summary { if (GuestMode.isOn(nowMillis)) "Guests are here" else "Guest card ready" },
            "stories" to summary { "5 stories" },
            "iss" to summary {
                ToolsSummaryText.iss(ToolsDiscoveryCache.passes.orEmpty().filter { it.endMillis > nowMillis })
            },
            "aurora" to summary { ToolsSummaryText.aurora(ToolsDiscoveryCache.aurora) },
            "speed" to summary { ToolsSummaryText.speed(ToolsSpeedCache.last) },
        )

    /** A failed feature never discards its neighbours or turns into an editable empty default. */
    private inline fun summary(read: () -> String): String = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        "Unavailable"
    }
}

/** The last completed speed test of this process, for the library card (nothing is persisted). */
internal object ToolsSpeedCache {
    data class Last(val downMbps: Double, val upMbps: Double)

    @Volatile var last: Last? = null
        private set

    fun record(downMbps: Double, upMbps: Double) {
        if (downMbps.isFinite() && upMbps.isFinite() && downMbps > 0 && upMbps > 0) last = Last(downMbps, upMbps)
    }
}

/** The summary wording, pure and unit-tested (ToolsSummaryTextTest). */
internal object ToolsSummaryText {
    fun timers(running: Int, soonestEnd: Long?, nowMs: Long): String {
        if (running == 0 || soonestEnd == null) return "Ready when you are"
        // An end time, not a countdown: the card is read once per visit and must never go stale.
        val at = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(soonestEnd))
        return "$running running · next ends $at"
    }

    fun reminders(due: List<Long?>, nowMs: Long): String {
        if (due.isEmpty()) return "Nothing to remind"
        val overdue = due.count { it != null && it < nowMs }
        if (overdue > 0) return "$overdue overdue"
        val endOfDay = Calendar.getInstance().apply {
            timeInMillis = nowMs; set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59)
        }.timeInMillis
        val today = due.count { it != null && it in nowMs..endOfDay }
        return if (today > 0) "$today due today" else "${due.size} saved"
    }

    fun countdown(label: String?, days: Int?): String = when {
        label == null || days == null -> "Add a date"
        days == 0 -> "$label is today"
        days == 1 -> "$label tomorrow"
        else -> "$label in $days days"
    }

    fun lamp(state: ApprovedLampState): String =
        if (state.red) "Red night light" else "${(state.brightness * 100).toInt()}% · ${if (state.warmth >= .5f) "warm" else "cool"}"

    fun cameras(count: Int): String = when (count) { 0 -> "No cameras yet"; 1 -> "1 camera"; else -> "$count cameras" }

    fun portalsNearby(online: Int): String = when (online) {
        0 -> "No Portals online"; 1 -> "1 Portal nearby"; else -> "$online Portals nearby"
    }

    fun iss(upcoming: List<IssPasses.Pass>): String {
        val next = upcoming.firstOrNull { it.visible } ?: return if (upcoming.isEmpty()) "See when it flies over" else "No visible pass soon"
        return "Next visible: " + IssPasses.timeLabel(next.startMillis)
    }

    /** A small dot before a state that needs a glance: green while something runs, red when overdue. */
    fun tone(summary: String): androidx.compose.ui.graphics.Color? = when {
        summary.contains("overdue") -> androidx.compose.ui.graphics.Color(0xFFE5484D)
        summary.contains("running") || summary == "Guests are here" -> androidx.compose.ui.graphics.Color(0xFF34C77B)
        else -> null
    }

    fun speed(last: ToolsSpeedCache.Last?): String =
        if (last == null) "Not run yet" else "Last: ${mbps(last.downMbps)} down · ${mbps(last.upMbps)} up Mbps"

    private fun mbps(value: Double): String =
        if (value < 10) String.format(Locale.US, "%.1f", value) else value.roundToLong().toString()

    fun aurora(status: Aurora.Status?): String =
        status?.headline?.substringBefore(" —")?.substringBefore(" - ")?.trim()?.takeIf { it.isNotEmpty() }?.let { "$it tonight" }
            ?: "Northern lights forecast"
}
