/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.immortal.launcher.settings.SettingsDomain
import com.immortal.launcher.settings.SettingsDomains
import com.immortal.launcher.settings.SettingsRegistry
import com.immortal.launcher.ui.components.OnResumeAfterFirstComposition
import org.json.JSONObject

/**
 * Current snapshot of one registry domain on a page, plus its apply. Every write goes through
 * the domain's `apply`, so validation and `onApplied` side effects match the phone remote.
 */
internal data class SettingsDomainState(
    val domain: SettingsDomain<Any>,
    val snapshot: Any,
    val editsEnabled: Boolean,
    /** Why nothing here may be changed at this Portal now; the page says it. */
    val kept: String? = null,
    val apply: (key: String, value: Any) -> Unit,
)

/** Domains that publish remote/background writes, so an open page stays current. */
private fun observeDomain(context: Context, domainId: String, changed: () -> Unit): (() -> Unit)? = when (domainId) {
    "immortal" -> ImmortalSettings.observeSnapshot(context, changed)
    else -> null
}

/** One state per domain the page draws; the screensaver and calendar share the write queue editor. */
@Composable
internal fun rememberSettingsDomainStates(page: String): Map<String, SettingsDomainState> {
    val domains = remember(page) { settingsPageDomains(page) }
    return domains.associateWith { id -> rememberSettingsDomainState(id) }
}

@Suppress("UNCHECKED_CAST")
@Composable
private fun rememberSettingsDomainState(domainId: String): SettingsDomainState {
    val domain = requireNotNull(SettingsRegistry.domain(domainId)) { "Unknown settings domain $domainId" }
        as SettingsDomain<Any>
    return if (domainId == SettingsDomains.screensaver.id || domainId == SettingsDomains.calendar.id) {
        rememberScreensaverDomainState(domain)
    } else {
        rememberPlainDomainState(domain)
    }
}

/** Screensaver writes run off the main thread through the existing queue; rows pause while saving. */
@Composable
private fun rememberScreensaverDomainState(domain: SettingsDomain<Any>): SettingsDomainState {
    val editor = rememberScreensaverEditor()
    @Suppress("UNCHECKED_CAST")
    val typed = domain as SettingsDomain<ScreensaverConfig.Settings>
    return SettingsDomainState(domain, editor.settings.value, !editor.applying.value) { key, value ->
        editor.apply(typed, key, value)
    }
}

@Composable
private fun rememberPlainDomainState(domain: SettingsDomain<Any>): SettingsDomainState {
    val application = LocalContext.current.applicationContext
    var snapshot by remember(domain) { mutableStateOf(domain.load(application)) }
    OnResumeAfterFirstComposition { snapshot = domain.load(application) }
    DisposableEffect(domain, application) {
        val stop = observeDomain(application, domain.id) { snapshot = domain.load(application) }
        onDispose { stop?.invoke() }
    }
    LaunchedEffect(domain) {
        com.immortal.launcher.settings.SettingsDomain.changes.collect { id -> if (id == domain.id) snapshot = domain.load(application) }
    }
    val kept = remember(domain, snapshot) { domain.keptFromHere(application, JSONObject()) }
    return SettingsDomainState(domain, snapshot, editsEnabled = kept == null, kept = kept) { key, value ->
        val body = JSONObject().put(key, value)
        val why = domain.keptFromHere(application, body)
        val applied = domain.applyHere(application, body)
        snapshot = domain.load(application)
        // A refused value (validation) flipped the row back with no word (found 2026-12-05).
        if (key !in applied) android.widget.Toast.makeText(application,
            why ?: "That setting couldn’t be changed", android.widget.Toast.LENGTH_LONG).show()
    }
}

/** Whether the photo frame screensaver is on, for pages that hide its rows while it is off. */
internal fun Map<String, SettingsDomainState>.screensaverOn(): Boolean =
    (this[SettingsDomains.screensaver.id]?.snapshot as? ScreensaverConfig.Settings)?.enabled ?: true

/**
 * For pages with their own write queue (Sounds, Screensaver, Sunrise…): reload when a phone/fleet/sync write lands in
 * [domainIds] while the page is open, which they otherwise saw only on resume (found 2026-12-05). [idle] says nothing
 * of the page's own is in flight (its own edits already read back), and [reload] reads the snapshot again.
 */
@Composable
internal fun ReloadOnDomainChanges(active: Boolean, domainIds: Set<String>, idle: () -> Boolean, reload: suspend () -> Unit) {
    val currentIdle = androidx.compose.runtime.rememberUpdatedState(idle)
    val currentReload = androidx.compose.runtime.rememberUpdatedState(reload)
    LaunchedEffect(active, domainIds) {
        if (!active) return@LaunchedEffect
        SettingsDomain.changes.collect { id -> if (id in domainIds && currentIdle.value()) currentReload.value() }
    }
}

/**
 * [domain]'s snapshot for a page whose own edits apply at once: read again after every write to it, from this page, a
 * phone, the fleet or sync. Drags and dialogs keep their own drafts, so a reload never replaces what someone is choosing.
 */
@Composable
internal fun <S> rememberLiveSettings(domain: SettingsDomain<S>): MutableState<S> {
    val context = LocalContext.current
    val state = remember(domain, context) { mutableStateOf(domain.load(context)) }
    ReloadOnDomainChanges(active = true, remember(domain) { setOf(domain.id) }, idle = { true }) {
        state.value = domain.load(context)
    }
    return state
}
