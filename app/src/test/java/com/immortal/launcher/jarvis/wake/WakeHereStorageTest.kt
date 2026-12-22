/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import com.immortal.launcher.PrefsPortal
import com.immortal.launcher.RemoteSnapshotPolicy
import com.immortal.launcher.settings.JarvisSettings
import com.immortal.launcher.settings.SettingsDomain
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The switch survives what storage and saved phone data can do to it: never on by accident, never lost on Family. */
class WakeHereStorageTest {
  @get:Rule val tmp = TemporaryFolder()
  private var portals = 0

  /** One Portal's disk; [restart] is the next app start, with [damaged] preference files loading as empty. */
  private inner class Disk {
    val dir: File = tmp.newFolder("p${portals++}")
    var portal = PrefsPortal(dir)
    val context get() = portal.context
    fun file(name: String) = File(dir, "shared_prefs/$name.xml").also { it.parentFile!!.mkdirs() }

    fun engine(value: String?) = value?.let { portal.prefs(ENGINE).edit().putString("engine", it).apply() }

    fun restart(vararg damaged: String): Disk = apply {
      val before = portal
      portal = PrefsPortal(dir)
      listOf(WakeHere.PREFS, ENGINE).filter { it !in damaged }.forEach { name ->
        val editor = portal.prefs(name).edit()
        before.prefs(name).all.forEach { (k, v) -> if (v is Boolean) editor.putBoolean(k, v) else editor.putString(k, v as String) }
        editor.apply()
      }
      damaged.forEach { file(it).writeText("<?xml version='1.0'?><map><bool na") }
    }
  }

  private fun migrated(engine: String?) = Disk().also { it.engine(engine); WakeHere.migrate(it.context) }

  @Test fun offWaitsForTheDisk() {
    val d = migrated("livekit")
    val before = d.portal.prefs(WakeHere.PREFS).commitCount
    WakeHere.set(d.context, false)
    assertEquals(before + 1, d.portal.prefs(WakeHere.PREFS).commitCount)
  }

  @Test fun aLostSwitchFileStaysOnOnlyWhereLivekitWasLastKnownOn() {
    for (engine in listOf(null, "oww", "micro", "livekit", "record", "off")) for (last in listOf(true, false)) {
      val d = migrated(engine)
      WakeHere.set(d.context, last)
      d.restart(WakeHere.PREFS)
      repeat(2) {
        WakeHere.migrate(d.context)
        assertEquals("engine=$engine last=$last start=$it", engine == "livekit" && last, WakeHere.isOn(d.context))
      }
    }
  }

  @Test fun aLostSwitchFileWithNoKnownValueIsOffEvenOnLivekit() {
    val d = Disk().also { it.engine("livekit") }.restart(WakeHere.PREFS) // damaged, and there never was a second copy
    WakeHere.migrate(d.context)
    assertFalse(WakeHere.isOn(d.context))
  }

  @Test fun aPersonCanTurnItOnAgainAfterALostFile() {
    val d = migrated("oww").restart(WakeHere.PREFS)
    WakeHere.set(d.context, true)
    assertTrue(WakeHere.isOn(d.context))
    d.restart()
    assertTrue(WakeHere.isOn(d.context))
  }

  @Test fun anUnreadableEngineFilePutsTheMigrationOffToTheNextStart() {
    val d = Disk().also { it.engine("livekit") }
    val good = d.portal
    d.restart(ENGINE)
    WakeHere.migrate(d.context)
    assertFalse("unknown means off", WakeHere.isOn(d.context))
    assertFalse("nothing decided yet", d.portal.prefs(WakeHere.PREFS).contains("on"))
    d.file(ENGINE).writeText("<map><string name=\"engine\">livekit</string></map>")
    d.portal = PrefsPortal(d.dir).also { p -> good.prefs(ENGINE).all.forEach { (k, v) -> p.prefs(ENGINE).edit().putString(k, v as String).apply() } }
    WakeHere.migrate(d.context)
    assertTrue(WakeHere.isOn(d.context))
  }

  @Test fun choosingAnEngineOverAnUnreadableFileNeverTurnsItOn() {
    val d = Disk().also { it.engine("oww") }.restart(ENGINE)
    WakeEngineChoice.choose(d.context, "livekit")
    d.file(ENGINE).delete()
    d.restart()
    WakeHere.migrate(d.context)
    assertFalse(WakeHere.isOn(d.context))
  }

  @Test fun aLostEngineFileCannotLoseTheOperatorsOff() {
    val d = migrated("livekit")
    d.engine("off")
    d.restart(ENGINE)
    assertFalse(WakeHere.allowed(d.context))
    WakeEngineChoice.choose(d.context, null)
    assertTrue("the operator chose again", WakeHere.allowed(d.context))
  }

  private val settings = SettingsDomain(id = "jarvis", title = "Jarvis", load = JarvisSettings.domain.load,
      specs = JarvisSettings.domain.specs, portalOnlyToTurnOn = JarvisSettings.domain.portalOnlyToTurnOn)

  @Test fun phoneSnapshotsAndScenesLeaveTheSwitchOut() {
    val d = migrated("livekit")
    val saved = RemoteSnapshotPolicy.values(d.context, listOf(settings)).getJSONObject("jarvis")
    assertFalse(saved.has("wakeOnScreens"))
    assertTrue("the rest is still there", saved.has("wakeSound"))
    val old = JSONObject().put("wakeOnScreens", false).put("wakeSound", false)
    assertTrue("one saved before the update still works", RemoteSnapshotPolicy.validateValues(settings, old))
    val result = RemoteSnapshotPolicy.applyVerified(d.context, settings, old)
    assertTrue(result.toString(), result.getBoolean("ok"))
    assertTrue("Family keeps listening", WakeHere.isOn(d.context))
    assertFalse(JarvisWakeConfig.load(d.context).wakeSound)
    val step = JSONObject().put("wakeOnScreens", false)
    assertTrue(RemoteSnapshotPolicy.validateValues(settings, step))
    assertTrue(RemoteSnapshotPolicy.applyVerified(d.context, settings, step).getBoolean("ok"))
    assertTrue(WakeHere.isOn(d.context))
  }

  private companion object { const val ENGINE = "hearthpane_wake_engine" }
}
