/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.immortal.launcher.settings.ControlCenterSettings
import com.immortal.launcher.settings.SettingsDomain
import com.immortal.launcher.ui.components.OnResume
import org.json.JSONObject

/**
 * Kids mode, as far as it reaches beyond Home Control's own pages. It is left with the kids PIN at this Portal or from a
 * paired phone, which is the grown-ups' and also their way back when no PIN was set. Household sync never touches the mode.
 */
internal object KidsLock {
  /** True is the strict side of each. */
  private val LOOSENED = listOf("kidsHideLocks", "kidsHideGarage", "kidsHideSecurity", "kidsHideCameras", "kidsHideValve",
      "kidsLockThermostat", "askUnlock", "askGarage", "askValve", "askScenes")

  /**
   * These are the household's, so a child could switch one off on a Portal in another room. A Portal in kids mode takes
   * only what makes it stricter; the rest waits until kids mode is left.
   */
  fun keptFromSync(s: ControlCenterConfig.Settings, body: JSONObject): Set<String> =
    if (!s.kids) emptySet() else LOOSENED.filter { body.opt(it) == false }.toSet()

  /** As saved now; what can't be read counts as kids mode. */
  fun on(context: Context): Boolean = runCatching { ControlCenterConfig.load(context).kids }.getOrDefault(true)

  const val NOT_HERE = "Not available in kids mode"

  /** Only how the map looks: a child may turn it. */
  private val HARMLESS = setOf("planStyle", "darkTheme", "reducedMotion")

  const val WITH_PIN = "Kids mode is on. To change this, leave it in Home Control with the kids PIN, or use a paired phone."
  const val NO_PIN = "Kids mode is on and no kids PIN is set. A grown-up can change this from a paired phone."
  const val PHONES = "Every phone paired with this Portal can turn kids mode off, a child's phone too. See and remove them in " +
      "Hearthpane Settings › Phone Remote."
  const val OTHER_APPS = "Other apps on this Portal, such as a browser or the Home Assistant app, can still be opened."
  /** Said before a PIN is set: afterwards it may be too late. */
  const val IF_FORGOTTEN = "If you forget this PIN, a paired phone can still turn kids mode off. Without one, the only way is " +
      "Android's own settings: Apps › Hearthpane › Storage › Clear data. That deletes everything Hearthpane keeps on this " +
      "Portal: its settings, paired phones, people and saved cameras."
  const val PIN_FIRST = "Set a kids PIN first, in Home Control › Settings › Kids & guests."

  /** In kids mode, where there is a PIN. */
  fun asksPin(context: Context): Boolean =
      runCatching { ControlCenterConfig.load(context).kids && ControlCenterConfig.hasKidsPin(context) }.getOrDefault(true)

  const val NO_CAMERAS = "Cameras are hidden in kids mode."

  /** "Hide cameras" means every camera on this Portal: the doorbell's picture and the saved ones too. */
  fun hidesCameras(s: ControlCenterConfig.Settings): Boolean = s.kids && s.kidsHideCameras

  /** As saved now; what can't be read counts as hidden. */
  fun hidesCameras(context: Context): Boolean =
      runCatching { hidesCameras(ControlCenterConfig.load(context)) }.getOrDefault(true)

  /** Why whoever stands at this Portal may not write [body] to Home Control's settings; null when they may. */
  fun refusal(s: ControlCenterConfig.Settings, hasPin: Boolean, body: JSONObject): String? = when {
    s.kids && body.length() > 0 && body.keys().asSequence().all { it in HARMLESS } -> null
    s.kids -> if (hasPin) WITH_PIN else NO_PIN
    // Without a PIN nobody at the Portal could leave it again.
    body.opt("portalMode") == ControlCenterConfig.MODE_KIDS && !hasPin -> PIN_FIRST
    else -> null
  }
}

/** [KidsLock.hidesCameras] for an open page: a grown-up may turn kids mode on from the phone while a camera shows. */
@Composable
internal fun rememberCamerasHidden(): Boolean {
  val context = LocalContext.current.applicationContext
  var hidden by remember { mutableStateOf(KidsLock.hidesCameras(context)) }
  OnResume { hidden = KidsLock.hidesCameras(context) }
  LaunchedEffect(context) {
    SettingsDomain.changes.collect { if (it == ControlCenterSettings.domain.id) hidden = KidsLock.hidesCameras(context) }
  }
  return hidden
}
