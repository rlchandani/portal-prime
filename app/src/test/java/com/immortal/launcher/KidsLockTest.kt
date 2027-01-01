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
    for (wrong in listOf("1111", "", "24680")) assertFalse(wrong, ControlCenterSettings.leaveKids(context, wrong))
    assertEquals(ControlCenterConfig.MODE_KIDS, mode())
    assertTrue(ControlCenterSettings.leaveKids(context, "2468"))
    assertEquals(ControlCenterConfig.MODE_FULL, mode())
    assertTrue("a grown-up again", ControlCenterSettings.setKidsPin(context, "1111"))
  }

  @Test fun withoutAPinTheWayBackIsThePhone() {
    kids(pin = null)
    assertFalse(ControlCenterSettings.leaveKids(context, ""))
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
    CcKidsPinAttempts.reset()
    val before = checkNotNull(KidsPass.free(context))
    kids()
    assertNull(KidsPass.free(context))
    assertFalse("kids mode was turned on while the code was up: no new one", before.holds(context))
    assertEquals(KidsPass.Try.WRONG to null, KidsPass.with(context, "1111", clock, null))
    val (result, pass) = KidsPass.with(context, "2468", clock, null)
    assertEquals(KidsPass.Try.RIGHT, result)
    assertTrue(checkNotNull(pass).holds(context))
    assertEquals("the code alone changes nothing", ControlCenterConfig.MODE_KIDS, mode())
  }

  @Test fun withoutAPinAPhoneCanStillBePaired() {
    kids(pin = null)
    assertNotNull(KidsPass.free(context))
  }

  @Test fun theTriesAreTheSameAsOnThePad() {
    CcKidsPinAttempts.reset()
    kids()
    repeat(CcPinEntry.MAX_TRIES - 1) { assertEquals(KidsPass.Try.WRONG, KidsPass.with(context, "1111", clock, null).first) }
    assertEquals(CcPinEntry.MAX_TRIES - 1, CcKidsPinAttempts.open(clock.elapsed).failures)
    assertEquals(KidsPass.Try.RESTING, KidsPass.with(context, "1111", clock, null).first)
    assertEquals("not even the right one while it rests", KidsPass.Try.RESTING to null, KidsPass.with(context, "2468", clock, null))
    val later = clock.copy(elapsed = clock.elapsed + CcPinEntry.LOCKOUT_MS)
    assertEquals(KidsPass.Try.RIGHT, KidsPass.with(context, "2468", later, null).first)
    CcKidsPinAttempts.reset()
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
    assertTrue(KidsLock.PHONES in CcSetLogic.modeConfirm(ControlCenterConfig.MODE_KIDS))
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
