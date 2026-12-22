/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import com.immortal.launcher.FleetBackupArchive
import com.immortal.launcher.PrefsPortal
import com.immortal.launcher.SettingsSyncEngine
import com.immortal.launcher.SyncLedger
import com.immortal.launcher.SyncPhase
import com.immortal.launcher.SyncRecord
import com.immortal.launcher.SyncVersion
import com.immortal.launcher.jarvis.wake.WakePolicy.Decision
import com.immortal.launcher.jarvis.wake.WakePolicy.Reason
import com.immortal.launcher.settings.JarvisSettings
import com.immortal.launcher.settings.SettingsDomain
import com.immortal.launcher.settings.SettingsSyncCatalog
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Who may open this room's microphone. Every combination of the old household value, the engine this Portal ran, what a
 * person here chose since, and everything that can arrive from outside (an older Portal's sync, a phone, a fleet engine
 * choice, a backup) ends with the switch where the person left it.
 */
class WakeHereTest {
  private val households = listOf(null, true, false)
  private val engines = listOf(null, "oww", "micro", "livekit", "record", "off")

  private class Portal(household: Boolean?, engine: String?) {
    private val store = PrefsPortal()
    val context = store.context
    val switch = store.prefs(WakeHere.PREFS)

    init {
      household?.let { store.prefs("hearthpane_jarvis_wake").edit().putBoolean("wake_on_screens", it).apply() }
      engine?.let { store.prefs("hearthpane_wake_engine").edit().putString("engine", it).apply() }
    }

    fun oldKey(on: Boolean) = store.prefs("hearthpane_jarvis_wake").edit().putBoolean("wake_on_screens", on).apply()

    fun decide(muted: Boolean = false): Decision = WakePolicy.decide(WakePolicy.Facts(
        enabled = WakeHere.isOn(context), operatorOff = WakeEngineChoice.off(context), muted = muted,
        micPermission = true, jarvisInstalled = true, modelReady = true, screenInteractive = true, dreaming = false,
        hostResumed = true, callActive = false, systemCall = false, micMuted = false, cameraInUse = false,
        micClaimed = false, handingOff = false))
  }

  /** The real Jarvis settings and rules, without the running detector behind them. */
  private val settings = SettingsDomain(id = JarvisSettings.domain.id, title = "Jarvis", load = JarvisSettings.domain.load,
      specs = JarvisSettings.domain.specs, portalOnlyKeys = JarvisSettings.domain.portalOnlyKeys,
      portalOnlyToTurnOn = JarvisSettings.domain.portalOnlyToTurnOn)

  private fun eachPortal(block: (household: Boolean?, engine: String?, portal: Portal) -> Unit) =
      households.forEach { h -> engines.forEach { e -> block(h, e, Portal(h, e)) } }

  @Test fun onlyAPortalOnTheLivekitEngineStartsOnWhateverTheHouseholdValueSaid() = eachPortal { household, engine, portal ->
    WakeHere.migrate(portal.context)
    assertEquals("household=$household engine=$engine", engine == "livekit", WakeHere.isOn(portal.context))
    assertEquals("household=$household engine=$engine", engine == "livekit", portal.decide() == Decision.Listen)
    assertEquals(engine == "livekit", JarvisWakeConfig.load(portal.context).wakeOnScreens)
  }

  @Test fun readingBeforeTheMigrationGivesTheSameAnswerAndStoresNothing() = eachPortal { _, engine, portal ->
    assertEquals(engine == "livekit", WakeHere.isOn(portal.context))
    assertEquals(0, portal.switch.writeCount)
  }

  @Test fun theMigrationRunsOnceSoALaterEngineChoiceNeverTurnsListeningOn() = eachPortal { household, engine, portal ->
    WakeHere.migrate(portal.context)
    val started = WakeHere.isOn(portal.context)
    engines.forEach { next ->
      WakeEngineChoice.choose(portal.context, next)
      WakeHere.migrate(portal.context) // the next app start
      assertEquals("household=$household $engine -> $next", started, WakeHere.isOn(portal.context))
      assertEquals("household=$household $engine -> $next", started && next != "off", portal.decide() == Decision.Listen)
    }
  }

  @Test fun anEngineChosenBeforeTheFirstMigrationStillSettlesTheSwitchFirst() {
    val portal = Portal(household = true, engine = null)
    WakeEngineChoice.choose(portal.context, "livekit")
    assertFalse(WakeHere.isOn(portal.context))
    assertEquals("livekit", WakeEngineChoice.choice(portal.context))
  }

  @Test fun aPersonsOffWinsOverEveryEngineAndEveryMessageFromOutside() = eachPortal { household, engine, portal ->
    WakeHere.migrate(portal.context)
    settings.apply(portal.context, JSONObject().put("wakeOnScreens", false))
    outside(portal)
    assertFalse("household=$household engine=$engine", WakeHere.isOn(portal.context))
    engines.forEach { next ->
      WakeEngineChoice.choose(portal.context, next)
      assertEquals("off with engine $next", Decision.Pause(Reason.DISABLED), portal.decide())
      assertFalse(WakeHere.allowed(portal.context))
    }
  }

  @Test fun nothingFromOutsideTurnsAMigratedPortalOn() = eachPortal { household, engine, portal ->
    WakeHere.migrate(portal.context)
    val before = portal.decide()
    outside(portal)
    assertEquals("household=$household engine=$engine", engine == "livekit", WakeHere.isOn(portal.context))
    assertEquals(before, portal.decide())
  }

  /** An older Portal's sync (live and stored), its backup, the raw old key, and a phone all asking for On. */
  private fun outside(portal: Portal) {
    val catalog = SettingsSyncCatalog.household
    assertEquals(emptySet<String>(), catalog.apply(portal.context, mapOf(KEY to true)))
    portal.oldKey(true)
    if (!WakeHere.isOn(portal.context)) {
      assertEquals(emptySet<String>() to setOf("wakeOnScreens"),
          settings.applyFromRemote(portal.context, JSONObject().put("wakeOnScreens", true)))
    }
  }

  @Test fun anOlderPortalsHouseholdValueIsRefusedByTheSync() {
    val catalog = SettingsSyncCatalog.household
    assertNull(catalog.wellFormed(KEY, true))
    assertFalse(KEY in catalog.keys)
    val record = SyncRecord(KEY, true, SyncVersion(99, "older-portal"), 1L)
    val merged = SettingsSyncEngine.mergeAll(SyncLedger(phase = SyncPhase.SYNCED), listOf(record), catalog::wellFormed)
    assertEquals(1, merged.rejected)
    assertTrue(merged.applied.isEmpty() && merged.ledger.records.isEmpty())
  }

  @Test fun aPersonHereTurnsItOnForEveryEngineExceptTheOperatorsOff() = eachPortal { household, engine, portal ->
    WakeHere.migrate(portal.context)
    settings.apply(portal.context, JSONObject().put("wakeOnScreens", true))
    val expected = if (engine == "off") Decision.Pause(Reason.OPERATOR_OFF) else Decision.Listen
    assertEquals("household=$household engine=$engine", expected, portal.decide())
    assertEquals(engine != "off", WakeHere.allowed(portal.context))
    assertEquals(if (engine == "off") Reason.OPERATOR_OFF else Reason.MUTED, (portal.decide(muted = true) as Decision.Pause).reason)
  }

  @Test fun aPhoneMayTurnItOff() {
    val portal = Portal(household = null, engine = "livekit").also { WakeHere.migrate(it.context) }
    assertEquals(setOf("wakeOnScreens") to emptySet<String>(),
        settings.applyFromRemote(portal.context, JSONObject().put("wakeOnScreens", false)))
    assertEquals(Decision.Pause(Reason.DISABLED), portal.decide())
  }

  @Test fun aBackupNeverCarriesTheSwitch() {
    assertFalse(FleetBackupArchive.isExportablePref(WakeHere.PREFS))
  }

  @Test fun theRowSaysWhatTheMicrophoneIsReallyDoing() {
    fun line(on: Boolean = true, decision: Decision? = Decision.Listen, mic: Boolean = true, recording: Boolean = false) =
        WakeStatusText.line(on, decision, mic, recording)
    assertEquals("Listening now.", line())
    assertTrue(line(on = false, decision = Decision.Pause(Reason.DISABLED), mic = false).startsWith("Off."))
    assertEquals("Stopping…", line(on = false))
    assertEquals("Starting…", line(decision = null, mic = false))
    assertEquals("Starting…", line(mic = false))
    assertTrue(line(recording = true).startsWith("Recording this room"))
    WakeHere.State.entries.mapNotNull { it.problem }.forEach { problem ->
      val text = WakeStatusText.line(false, Decision.Pause(Reason.DISABLED), micActive = false, recording = false, problem = problem)
      assertTrue(text, text.startsWith("Off: ") && problem in text)
    }
    Reason.entries.filter { it != Reason.DISABLED }.forEach {
      val text = line(decision = Decision.Pause(it), mic = false)
      assertTrue(text, text.startsWith("Paused: ") && text.endsWith("."))
    }
  }

  private companion object { const val KEY = "jarvis.wakeOnScreens" }
}
