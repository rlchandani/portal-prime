/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.settings.ControlCenterSettings
import com.immortal.launcher.settings.SettingsSyncCatalog
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KidsLockTest {
  private val domain = ControlCenterSettings.domain
  private val portal = PrefsPortal()
  private val context = portal.context

  private fun mode() = ControlCenterConfig.load(context).portalMode
  private fun kids(pin: String? = "2468") {
    pin?.let { ControlCenterConfig.setKidsPin(context, it) }
    ControlCenterConfig.setPortalMode(context, ControlCenterConfig.MODE_KIDS)
  }

  /** Each applied change ends in [RoomSignals] on the main thread. Without these two the class passes only after one that left a Handler there. */
  private lateinit var mainThread: List<AutoCloseable>
  /** [RoomSignals] keeps its first Handler for good, so its lazy one is put back as it was before each test. */
  private val signalsMain = checkNotNull(RoomSignals::class.java.getDeclaredField("main\$delegate").apply { isAccessible = true }.get(null))
  private val signalsMainBefore = listOf("initializer", "_value")
      .map { signalsMain.javaClass.getDeclaredField(it).apply { isAccessible = true } }.associateWith { it.get(signalsMain) }

  @org.junit.Before fun aMainThreadAndNoTriesYet() {
    CcKidsPinAttempts.forgetProcess()
    mainThread = listOf(org.mockito.Mockito.mockStatic(android.os.Looper::class.java),
        org.mockito.Mockito.mockConstruction(android.os.Handler::class.java))
  }

  @org.junit.After fun nothingStays() {
    mainThread.forEach { it.close() }
    signalsMainBefore.forEach { (field, value) -> field.set(signalsMain, value) }
    CcKidsPinAttempts.forgetProcess()
  }

  private fun body(key: String, value: Any) = JSONObject().put(key, value)

  @Test fun inKidsModeNothingButTheLookOfTheMapIsChangedAtThePortal() {
    for (pin in listOf("2468", null)) {
      val portal = PrefsPortal()
      pin?.let { ControlCenterConfig.setKidsPin(portal.context, it) }
      ControlCenterConfig.setPortalMode(portal.context, ControlCenterConfig.MODE_KIDS)
      val s = ControlCenterConfig.load(portal.context)
      val why = if (pin == null) KidsLock.NO_PIN else KidsLock.WITH_PIN
      val look = setOf("planStyle", "darkTheme", "reducedMotion")
      for (spec in domain.specs) {
        val refusal = domain.keptFromHere(portal.context, body(spec.key, domain.flatJson(s).get(spec.key)))
        if (spec.key in look) assertNull(spec.key, refusal) else assertEquals(spec.key, why, refusal)
      }
      assertEquals("the page shows its rows as locked", why, domain.keptFromHere(portal.context, JSONObject()))
      assertEquals("nothing slips in beside something harmless", why,
          domain.keptFromHere(portal.context, body("planStyle", "iso").put("portalMode", "full")))
    }
  }

  @Test fun aRefusedChangeChangesNothing() {
    kids()
    assertEquals(emptySet<String>(), domain.applyHere(context, body("portalMode", "full")))
    assertEquals(emptySet<String>(), domain.applyHere(context, body("portalMode", "banners")))
    assertEquals(emptySet<String>(), domain.applyHere(context, body("kidsHideLocks", false)))
    assertFalse(ControlCenterSettings.set(context, "kidsHideCameras", false))
    val s = ControlCenterConfig.load(context)
    assertEquals(ControlCenterConfig.MODE_KIDS, s.portalMode)
    assertTrue(s.kidsHideLocks && s.kidsHideCameras)
  }

  @Test fun onlyTheRightPinLeavesItAndItCanNotBeReplacedFirst() {
    kids()
    assertFalse(ControlCenterSettings.setKidsPin(context, "1111"))
    for (wrong in listOf("1111", "", "24680"))
      assertEquals(wrong, KidsPins.Result.WRONG, ControlCenterSettings.leaveKids(context, wrong, clock, null).result)
    assertEquals(ControlCenterConfig.MODE_KIDS, mode())
    assertEquals(KidsPins.Result.RIGHT, ControlCenterSettings.leaveKids(context, "2468", clock, null).result)
    assertEquals(ControlCenterConfig.MODE_FULL, mode())
    assertTrue("a grown-up again", ControlCenterSettings.setKidsPin(context, "1111"))
  }

  @Test fun withoutAPinTheWayBackIsThePhone() {
    kids(pin = null)
    assertEquals(KidsPins.Result.WRONG, ControlCenterSettings.leaveKids(context, "", clock, null).result)
    assertEquals(ControlCenterConfig.MODE_KIDS, mode())
    val (applied, refused) = domain.applyFromRemote(context, body("portalMode", "full"))
    assertEquals(setOf("portalMode") to emptySet<String>(), applied to refused)
    assertEquals(ControlCenterConfig.MODE_FULL, mode())
  }

  @Test fun kidsModeBeginsAtThePortalOnlyWithAPin() {
    assertEquals(KidsLock.PIN_FIRST, domain.keptFromHere(context, body("portalMode", "kids")))
    assertEquals(emptySet<String>(), domain.applyHere(context, body("portalMode", "kids")))
    ControlCenterConfig.setKidsPin(context, "2468")
    assertNull(domain.keptFromHere(context, body("portalMode", "kids")))
    for (key in listOf("kidsHideLocks", "askUnlock")) assertNull(key, domain.keptFromHere(context, body(key, false)))
  }

  /** Another Portal has no say in whether this one is in kids mode. What is hidden there is the household's. */
  @Test fun syncNeverTouchesTheMode() {
    kids()
    assertTrue("controlcenter.portalMode" in SettingsSyncCatalog.NEVER_SYNC)
    assertEquals(emptySet<String>(), SettingsSyncCatalog.household.apply(context, mapOf("controlcenter.portalMode" to "full")))
    assertEquals(ControlCenterConfig.MODE_KIDS, mode())
  }

  @Test fun hiddenMeansEveryCamera() {
    assertFalse(KidsLock.hidesCameras(context))
    kids()
    assertTrue(KidsLock.hidesCameras(context))
    domain.applyFromRemote(context, body("kidsHideCameras", false))
    assertFalse("the parents chose to show them", KidsLock.hidesCameras(context))
    assertTrue("unreadable", KidsLock.hidesCameras(org.mockito.Mockito.mock(android.content.Context::class.java)))
  }

  /** Every place that draws a camera asks; the pages can only be read from their source here. */
  @Test fun everyCameraPageAsksKidsModeFirst() {
    val folder = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }.resolve("com/immortal/launcher")
    fun source(name: String) = folder.resolve(name).readText()
    val drawing = folder.walkTopDown().filter { it.extension == "kt" }
        .filter { f -> Regex("HaCameraFeed\\(ctx|HaCameraFeed\\(context|CameraStreamPlayer\\(this").containsMatchIn(f.readText()) }.map { it.name }.toSet()
    assertEquals("a new one must ask as well", setOf("DoorbellCardOverlay.kt", "HaCameraViewer.kt", "ControlCenterCameraFeed.kt",
        "CameraViewerActivity.kt"), drawing)
    assertTrue("if (rememberCamerasHidden()) CamerasHidden(onBack = { finish() })\n                    else if (haCamera != null)" in
        source("CameraViewerActivity.kt"))
    assertTrue("card.camera.isNotBlank() && !KidsLock.hidesCameras(ctx)" in source("DoorbellCardOverlay.kt"))
    assertTrue("if (rememberCamerasHidden()) ToolsPanel" in source("ApprovedToolsHome.kt"))
  }

  private val clock = CcPinClock(elapsed = 1_000L, wall = 1_000L, boot = 1)

  @Test fun inKidsModeThePairingCodeNeedsThePin() {
    val before = checkNotNull(KidsPass.free(context))
    kids()
    assertNull(KidsPass.free(context))
    assertFalse("kids mode was turned on while the code was up: no new one", before.holds(context, clock.elapsed))
    assertNull(KidsPass.with(context, "1111", clock, null).second)
    val pass = checkNotNull(KidsPass.with(context, "2468", clock, null).second)
    assertTrue(pass.asked && pass.holds(context, clock.elapsed + KidsPass.LASTS_MS - 1))
    assertFalse("a page left open is no open door", pass.holds(context, clock.elapsed + KidsPass.LASTS_MS))
    assertEquals("the code alone changes nothing", ControlCenterConfig.MODE_KIDS, mode())
  }

  @Test fun withoutAPinAPhoneCanStillBePaired() {
    kids(pin = null)
    assertNotNull(KidsPass.free(context))
  }

  /** The pad is open with no tries, four wrong ones follow on the pairing card, then the pad goes on. */
  @Test fun guessingIsNotSplitBetweenTwoScreens() {
    kids()
    val pad = CcKidsPinAttempts.open(clock.elapsed)
    repeat(CcPinEntry.MAX_TRIES - 1) {
      assertEquals(KidsPins.Result.WRONG, KidsPass.with(context, "1111", clock, null).first.result)
    }
    pad.press('1', clock.elapsed)
    assertEquals("the fifth, wherever it is typed", KidsPins.Result.RESTING, ControlCenterSettings.leaveKids(context, "1111", clock, null).result)
    val answer = ControlCenterSettings.leaveKids(context, "2468", clock, null)
    assertEquals("not even the right one while it rests", KidsPins.Result.RESTING, answer.result)
    assertEquals(CcPinEntry.LOCKED, answer.entry.error)
    assertEquals(ControlCenterConfig.MODE_KIDS, mode())
    val later = clock.copy(elapsed = clock.elapsed + CcPinEntry.LOCKOUT_MS)
    assertEquals(KidsPins.Result.RIGHT, KidsPass.with(context, "2468", later, null).first.result)
    val folder = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }.resolve("com/immortal/launcher")
    assertEquals("only one place counts", setOf("KidsPass.kt"), folder.walkTopDown()
        .filter { it.extension == "kt" && Regex("CcKidsPinAttempts\\.(keep|reset)\\(").containsMatchIn(it.readText()) }.map { it.name }.toSet())
  }

  /** A child has used up the tries. The grown-up waits 30 s and types the PIN, or takes the phone at once. */
  @Test fun afterTooManyTriesAGrownUpStillGetsOut() {
    kids()
    repeat(CcPinEntry.MAX_TRIES) { ControlCenterSettings.leaveKids(context, "1111", clock, null) }
    val almost = clock.copy(elapsed = clock.elapsed + CcPinEntry.LOCKOUT_MS - 1)
    assertEquals(KidsPins.Result.RESTING, ControlCenterSettings.leaveKids(context, "2468", almost, null).result)
    val rested = clock.copy(elapsed = clock.elapsed + CcPinEntry.LOCKOUT_MS)
    assertEquals(KidsPins.Result.RIGHT, ControlCenterSettings.leaveKids(context, "2468", rested, null).result)
    assertEquals(ControlCenterConfig.MODE_FULL, mode())

    kids()
    repeat(CcPinEntry.MAX_TRIES) { ControlCenterSettings.leaveKids(context, "1111", rested, null) }
    assertEquals(setOf("portalMode"), domain.applyFromRemote(context, body("portalMode", "full")).first)
    assertEquals("the phone doesn't wait for the rest", ControlCenterConfig.MODE_FULL, mode())
  }

  @Test fun theCodeOnScreenEndsWhenKidsModeBegins() {
    RemotePairing.resetForTest()
    try {
      ControlCenterConfig.setKidsPin(context, "2468")
      RemotePairing.newPin()
      assertNotNull(RemotePairing.currentPin())
      domain.applyFromRemote(context, body("portalMode", "kids"))
      assertNull(RemotePairing.currentPin())
    } finally { RemotePairing.resetForTest() }
  }

  /** A child switches a lock off on the Portal in the next room, which is in full mode. */
  @Test fun anotherPortalCanOnlyMakeKidsModeStricter() {
    val loose = listOf("kidsHideLocks", "kidsHideGarage", "kidsHideSecurity", "kidsHideCameras", "kidsHideValve", "askUnlock",
        "askGarage", "askValve", "askScenes")
    val household = SettingsSyncCatalog.household
    kids()
    assertEquals(emptySet<String>(), household.apply(context, loose.associate { "controlcenter.$it" to false }))
    val now = domain.flatJson(context)
    for (key in loose) assertEquals(key, true, now.get(key))
    assertEquals(setOf("controlcenter.kidsLockThermostat", "controlcenter.warningAfterMin"),
        household.apply(context, mapOf("controlcenter.kidsLockThermostat" to true, "controlcenter.warningAfterMin" to 20)))
    assertEquals(emptySet<String>(), household.apply(context, mapOf("controlcenter.kidsLockThermostat" to false)))
    ControlCenterSettings.leaveKids(context, "2468", clock, null)
    assertEquals(loose.size, household.apply(context, loose.associate { "controlcenter.$it" to false }).size)
  }

  @Test fun homeAssistantsOwnPageStaysShutAndAnUnknownModeIsTheStrictOne() {
    val dashboard = HomeDashboardTestPrefs("https://dashboard.invalid/")
    dashboard.controlCenter.edit().putString("portal_mode", "kids").apply()
    org.mockito.Mockito.mockStatic(android.widget.Toast::class.java, org.mockito.Mockito.RETURNS_MOCKS).use {
      assertFalse(HomeDashboardActivity.openDashboard(dashboard.context))
    }
    org.mockito.Mockito.verify(dashboard.context, org.mockito.Mockito.never()).startActivity(org.mockito.ArgumentMatchers.any())
    portal.prefs("hearthpane_control_center").edit().putString("portal_mode", "toddler").apply()
    assertEquals(ControlCenterConfig.MODE_KIDS, mode())
  }

  /** Codes are made in one place, and that one asks for the pass. The fleet's own test code needs the fleet token. */
  @Test fun noOtherScreenMakesAPairingCode() {
    val folder = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }.resolve("com/immortal/launcher")
    assertEquals(setOf("RemotePairUi.kt", "FleetAndroidHost.kt"),
        folder.walkTopDown().filter { it.extension == "kt" && "RemotePairing.newPin(" in it.readText() }.map { it.name }.toSet())
    val ui = folder.resolve("RemotePairUi.kt").readText()
    assertEquals(1, Regex("= RemotePairing\\.newPin|to RemotePairing\\.newPin").findAll(ui).count())
    assertTrue("if (pass.holds(app)) enableRemoteAndMintPin(app) else null to null" in ui)
  }

  @Test fun whatAPinMeansIsSaidBeforeItIsSet() {
    for (line in listOf(KidsLock.PHONES, KidsLock.OTHER_APPS)) assertTrue(line, line in CcSetLogic.modeConfirm(ControlCenterConfig.MODE_KIDS))
    // Without a PIN kids mode begins straight after one is set, so that page has to say all of it.
    val page = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        .resolve("com/immortal/launcher/ControlCenterSettingsScreenPin.kt").readText()
    assertTrue("for (line in listOf(KidsLock.OTHER_APPS, KidsLock.PHONES, KidsLock.IF_FORGOTTEN))" in page)
    for (word in listOf("paired phone", "Clear data", "deletes")) assertTrue(word, word in KidsLock.IF_FORGOTTEN)
  }

  /** A new screen that writes these settings must go through the lock as well. */
  @Test fun noScreenWritesAroundTheLock() {
    val folder = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }.resolve("com/immortal/launcher")
    val sources = folder.walkTopDown().filter { it.extension == "kt" }.associate { it.name to it.readText() }
    val setter = Regex("ControlCenterConfig\\.set[A-Z]")
    assertEquals(setOf("ControlCenterSettings.kt"), sources.filterValues { setter.containsMatchIn(it) }.keys -
        setOf("ControlCenterConfig.kt"))
    assertEquals(setOf("ControlCenterSettings.kt"),
        sources.filterKeys { it == "ControlCenterSettings.kt" || !it.startsWith("SettingsDomain") }
            .filterValues { "ControlCenterSettings.domain.apply" in it || "\"controlcenter\", JSONObject" in it || "domain.apply(context, JSONObject().put(\"portalMode\"" in it }.keys)
    val editor = checkNotNull(sources["SettingsDomainEditors.kt"]).substringAfter("private fun rememberPlainDomainState")
    assertTrue("domain.applyHere(application, body)" in editor && "domain.apply(" !in editor)
    assertNotNull(sources["KidsLock.kt"])
  }
}
