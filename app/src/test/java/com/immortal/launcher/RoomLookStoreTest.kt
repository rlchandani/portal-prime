/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.RoomLookFixtures.BUTTON
import com.immortal.launcher.RoomLookFixtures.HOOK
import com.immortal.launcher.RoomLookFixtures.MemoryStore
import com.immortal.launcher.RoomLookFixtures.USER
import com.immortal.launcher.RoomLookFixtures.at
import com.immortal.launcher.RoomLookFixtures.mark
import com.immortal.launcher.RoomLookFixtures.pairing
import com.immortal.launcher.RoomLookFixtures.repository
import com.immortal.launcher.settings.SettingsDomains
import com.immortal.launcher.settings.SettingsSyncCatalog
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sealed store, and that nothing outside this Portal's own screens can read it or turn the feature on. */
class RoomLookStoreTest {
  private val oldTarget = checkNotNull(RoomLookTarget.of("https://old.example", OLD_HOOK))
  private val full = RoomLookState(pairing, listOf(at("09:00"), at("10:00")), owedCards = listOf(oldTarget))

  // --- codec and repository -----------------------------------------------------------------------

  @Test fun theStateSurvivesARoundTrip() {
    assertEquals(full, RoomLookCodec.decode(RoomLookCodec.encode(full)))
    assertEquals(RoomLookState(), RoomLookCodec.decode(RoomLookCodec.encode(RoomLookState())))
  }

  @Test fun anythingOddReadsAsNotPaired() {
    val good = RoomLookCodec.encode(full)
    listOf(null, "", "not json", "[]", "{}", good.replace("\"v\":1", "\"v\":2"), good.replace("https:", "http:"),
        good.replace(HOOK, "short"), good.replace(USER, "someone"), good.replace(mark, "x"),
        good.replace(BUTTON, "switch.lamp"), good.replace("\"button\"", "\"other\""),
        good.replace("https://old.example", "http://old.example"), good.replace(OLD_HOOK, "short"), good.replace("[[", "[7,["),
        """{"v":1,"cards":true,"asked":[]}""", """{"v":1,"asked":[]}""",
        """{"v":1,"cards":[],"asked":[],"pair":null}""", """{"v":1,"cards":[],"asked":[],"pair":"x"}""",
        """{"v":1,"cards":[],"asked":[${List(21) { "[1,1,1]" }.joinToString(",")}]}""",
    ).forEach { assertEquals(it, RoomLookState(), RoomLookCodec.decode(it)) }
  }

  @Test fun owedCardsAreKeptPerTargetAndNeverPastTheCap() {
    val store = MemoryStore()
    val repo = repository(store)
    val targets = (1..RoomLookRepository.MAX_OWED).map { checkNotNull(RoomLookTarget.of("https://ha$it.example", HOOK)) }
    targets.forEach { assertTrue(repo.oweCard(it)) }
    assertFalse(repo.oweCard(oldTarget))
    assertTrue(repo.cardSettled(targets[1]))
    assertEquals(targets - targets[1], repository(store).state.owedCards)
  }

  @Test fun aBrokenStoreIsOffAndAFailedWriteChangesNothing() {
    val store = MemoryStore(RoomLookCodec.encode(full))
    assertEquals(full, repository(store).state)
    val repo = repository(store)
    store.broken = true
    assertFalse(repo.update { it.copy(pairing = null) })
    assertEquals(full, repo.state)
    assertEquals(RoomLookState(), repository(store).state)
  }

  @Test fun aFailedReadIsNotAnEmptyStoreAndNothingOverwritesTheFile() {
    val store = MemoryStore(RoomLookCodec.encode(full), unreadable = true)
    val before = store.text
    val warnings = mutableListOf<String>()
    val repo = RoomLookRepository(store) { warnings += it }
    assertFalse(repo.readable)
    assertFalse(repo.update { it.copy(asked = listOf(at("11:00"))) })
    assertFalse(repo.oweCard(oldTarget))
    assertEquals(before, store.text)
    assertEquals("said once", 1, warnings.size)
    store.unreadable = false
    assertEquals("read again by itself", full, repo.state)
    assertTrue(repo.readable)
    assertTrue(repo.cardSettled(oldTarget))
    assertEquals(full.copy(owedCards = emptyList()), repository(store).state)
  }

  @Test fun anUnreadableStoreRefusesEverythingUntilItReads() {
    val store = MemoryStore(RoomLookCodec.encode(full), unreadable = true)
    val before = store.text
    val gate = RoomLookGate(repository(store))
    val noon = at("12:00")
    fun allow() = gate.allow(RoomLookTime.ONE_HOUR, noon, RoomLookFixtures.person, RoomLookFixtures.fine)
    assertEquals(RoomLookRefusal.UNREADABLE, gate.pair(pairing, RoomLookFixtures.person))
    assertEquals(RoomLookRefusal.UNREADABLE, allow())
    assertEquals(RoomLookStart.Refused(RoomLookRefusal.UNREADABLE), gate.begin(noon, RoomLookFixtures.fine))
    assertEquals(before, store.text)
    store.unreadable = false
    assertNull("still paired", allow())
  }

  @Test fun onlyForgettingThrowsAnUnreadableFileAway() {
    val store = MemoryStore(RoomLookCodec.encode(full), unreadable = true)
    val gate = RoomLookGate(repository(store))
    assertEquals("a card may have been owed", RoomLookForgotten.CARD_FAILED, gate.forget { })
    assertNull(store.text)
    assertNull("can be paired again", gate.pair(pairing, RoomLookFixtures.person))
    val stuck = MemoryStore(RoomLookCodec.encode(full), broken = true)
    assertEquals(RoomLookForgotten.NOT_ERASED, RoomLookGate(repository(stuck)).forget { })
    assertNotNull(stuck.text)
  }

  // --- the address and the secrets ----------------------------------------------------------------

  @Test fun onlyAPlainHttpsAddressIsATarget() {
    listOf("http://ha.example", "ha.example", "", "ftp://ha.example", "https://me:pw@ha.example", "https://ha.example/?a=1",
        "https://ha.example/#x").forEach { assertNull(it, RoomLookTarget.of(it, HOOK)) }
    listOf("", "short", "$HOOK/../../x", "a".repeat(129)).forEach { assertNull(it, RoomLookTarget.of("https://ha.example", it)) }
    assertEquals("https://ha.example/api/webhook/$HOOK", RoomLookTarget.of("https://ha.example", HOOK)?.url().toString())
    assertEquals("https://ha.example:8123/ha/api/webhook/$HOOK",
        RoomLookTarget.of("https://ha.example:8123/ha/", HOOK)?.url().toString())
  }

  @Test fun onlyAButtonAndAUserIdMakeAPairing() {
    val target = RoomLookFixtures.target
    assertNotNull(RoomLookPairing.of(target, USER, mark, "button.doorway_picture"))
    listOf("", "button.", "switch.lamp", "button.A", "button.a/../b", "xinput_button.a").forEach {
      assertNull(it, RoomLookPairing.of(target, USER, mark, it))
    }
    listOf("", "null", USER.uppercase(), USER.dropLast(1)).forEach { assertNull(it, RoomLookPairing.of(target, it, mark, BUTTON)) }
    assertEquals("https://ha.example/api/states", target.api("api/states").toString())
  }

  @Test fun aNewWebhookIdIsLongAndNeverTheSame() {
    val a = RoomLookTarget.newWebhookId()
    assertEquals(64, a.length)
    assertNotEquals(a, RoomLookTarget.newWebhookId())
    assertNotNull(RoomLookTarget.of("https://ha.example", a))
  }

  @Test fun printingTheStateShowsNoSecret() {
    val text = "$full ${full.pairing} ${full.pairing?.target}"
    listOf(HOOK, OLD_HOOK, USER, mark, BUTTON, "ha.example", "old.example").forEach { assertFalse(it, it in text) }
  }

  // --- who can't reach it -------------------------------------------------------------------------

  private val sources = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
      .first { it.isDirectory }

  private fun kotlin(): List<File> = sources.walkTopDown().filter { it.extension == "kt" }.toList()

  /** Where the feature is named at all. A later stage adds its own screens here, never a network route. */
  private val mayMention = setOf("FleetSecretPaths.kt", "WhosThereSettingsBlocks.kt", "HomeLauncherScreen.kt",
      "LampActivity.kt", // only whether a household card covers the lamp, before its timer turns the screen off
      "PhotoFramePreviewActivity.kt", "PhotoDreamService.kt",
      "ImmortalApp.kt") // only the "No current picture" card that a restart left owed

  @Test fun nothingElseInTheAppReachesIt() {
    val named = Regex("RoomLook[A-Z]|room_look|room\\.look") // plain RoomLook is a colour choice in the floor-plan editor
    val found = kotlin().filter { !it.name.startsWith("RoomLook") && named.containsMatchIn(it.readText()) }.map { it.name }.toSet()
    assertEquals(mayMention, found)
  }

  @Test fun noRemoteSurfaceNamesIt() {
    // Stays true when the screens arrive: fleet, phone remote, MQTT, sync and backup never get a way in.
    val outside = Regex("^(Fleet|Remote|Mqtt|SettingsSync|HaShare|CcRemote|Notify|HomeRoutines|Hearthpane).*")
    val found = kotlin().filter { outside.matches(it.name) || it.parentFile.name == "settings" }
        .filter { it.name !in mayMention && "RoomLook" in it.readText() }.map { it.name }
    assertTrue("$found", found.isEmpty())
  }

  @Test fun oneClosedScreenAndNoSetting() {
    val manifest = File(sources, "../../../../AndroidManifest.xml").canonicalFile.readText()
    val screens = Regex("<(activity|activity-alias|service|receiver|provider)\\b[^>]*RoomLook[^>]*>").findAll(manifest).map { it.value }.toList()
    assertEquals(1, screens.size)
    val screen = screens.single()
    assertTrue("android:name=\".RoomLookActivity\"" in screen && "android:exported=\"false\"" in screen)
    assertTrue("no intent filter: nothing can link to it", screen.endsWith("/>"))
    val keys = (SettingsDomains.all + SettingsDomains.syncOnly).flatMap { d -> d.specs.map { "${d.id}.${it.key}" } } +
        SettingsSyncCatalog.household.keys
    val named = keys.filter { Regex("room_?(look|picture)", RegexOption.IGNORE_CASE).containsMatchIn(it) }
    assertTrue("$named", named.isEmpty())
  }

  @Test fun onlySettingsPairsForgetsAndAllows() {
    // Other features have a "gate" too; a file that doesn't name this one can't hold ours ([nothingElseInTheAppReachesIt]).
    val mine = kotlin().filter { "RoomLook" in it.readText() }
    fun callers(call: String) = mine.filter { Regex(call).containsMatchIn(it.readText()) }.map { it.name }.toSet()
    assertEquals(setOf("RoomLookPairDialog.kt"), callers("RoomLookPortal\\.(find|pair|forget)\\("))
    assertEquals(setOf("RoomLookSettings.kt"), callers("RoomLookPortal\\.allow\\("))
    assertEquals(setOf("RoomLookSettings.kt"), callers("RoomLookPairDialog\\((?!onDismiss: )"))
    assertEquals("the gate itself", setOf("RoomLookPortal.kt"), callers("\\bgate\\.(pair|forget|allow)\\b"))
    assertEquals("a press only", setOf("RoomLookOnPress.kt"), callers("\\bgate\\.begin\\("))
    assertEquals(setOf("RoomLookPortal.kt"), callers("(?<!class )RoomLook(Listener|OnPress|Sender|Later)\\("))
    val dialog = File(sources, "RoomLookPairDialog.kt").readText()
    assertTrue("it shows the webhook id", "ApprovedSettingsDialog(RoomLookCopy.CONNECT, onDismiss, secure = true)" in dialog)
    val hold = dialog.substringAfter("HoldToConfirm(").substringBefore("\n          }\n")
    assertTrue("held, and asked at that moment", hold.indexOf("person(held = true)") in 0 until hold.indexOf("pair(context,"))
  }

  @Test fun settingsOffersToForgetWhateverIsLeft() {
    assertEquals(RoomLookSetup(paired = false, kept = false, readable = true), RoomLookSetup.of(repository(), mark))
    assertEquals(RoomLookSetup(paired = true, kept = true, readable = true), RoomLookSetup.of(repository(MemoryStore(RoomLookCodec.encode(full))), mark))
    val owed = RoomLookCodec.encode(full.copy(pairing = null))
    assertEquals(RoomLookSetup(paired = false, kept = true, readable = true), RoomLookSetup.of(repository(MemoryStore(owed)), mark))
    val lost = repository(MemoryStore(RoomLookCodec.encode(full), unreadable = true))
    assertEquals(RoomLookSetup(paired = false, kept = true, readable = false), RoomLookSetup.of(lost, mark))
    RoomLookGate(lost).forget { }
    assertEquals(RoomLookSetup(paired = false, kept = false, readable = true), RoomLookSetup.of(lost, mark))
  }

  /** Seen before any request found out and erased the pairing, and afterwards. */
  @Test fun aChangedHomeAssistantIsNotCalledConnected() {
    val store = repository(MemoryStore(RoomLookCodec.encode(full)))
    listOf(RoomLookPairing.mark("https://new.example", "fixture-token"), null).forEach {
      val setup = RoomLookSetup.of(store, it)
      assertEquals(RoomLookSetup(paired = false, kept = true, readable = true, changed = true), setup)
      assertEquals(RoomLookCopy.CHANGED, RoomLookCopy.standing(setup))
    }
    assertEquals(RoomLookCopy.CONNECTED, RoomLookCopy.standing(RoomLookSetup.of(store, mark)))
    store.update { it.copy(pairing = null) }
    assertEquals(RoomLookCopy.NOT_CONNECTED, RoomLookCopy.standing(RoomLookSetup.of(store, mark)))
    val page = File(sources, "RoomLookSettings.kt").readText()
    assertTrue("after a refused yes", "changes++" in page.substringAfter("RoomLookPortal.allow(").substringBefore("\n    }\n"))
    assertTrue("back on the page", "changes++" in page.substringAfter("OnResumeAfterFirstComposition {").substringBefore("\n  }\n"))
    assertTrue("setup?.paired == false" in page.substringBefore("NavRow(RoomLookCopy.CONNECT,"))
  }

  @Test fun pairingNeedsAPersonHoldingTheButtonHere() {
    val person = RoomLookFixtures.person
    listOf(person.copy(held = false), person.copy(remoteQuiet = false), person.copy(appUpMs = 0L)).forEach {
      val store = MemoryStore()
      assertEquals(RoomLookRefusal.NEEDS_PERSON, RoomLookGate(repository(store)).pair(pairing, it))
      assertNull(store.text)
    }
  }

  @Test fun fleetFileRoutesRefuseTheStore() {
    val root = File(Files.createTempDirectory("app").toFile(), "no_backup")
    val dir = File(root, RoomLookRepository.DIR).apply { mkdirs() }
    assertTrue(FleetSecretPaths.isBlocked(dir))
    assertTrue(FleetSecretPaths.isBlocked(File(dir, "look.bin")))
    assertTrue(FleetSecretPaths.isBlocked(File(root, "other/../${RoomLookRepository.DIR}/look.bin.tmp")))
    assertTrue(FleetSecretPaths.isPrivate(File(dir, "look.bin")))
  }

  @Test fun noBackupCarriesIt() {
    assertTrue(FleetBackupArchive.DATA_FILES.none { RoomLookRepository.DIR in it })
    val store = File(sources, "RoomLookStore.kt").readText()
    assertTrue("Android leaves no_backup out of its own backups", "noBackupFilesDir" in store)
    val mine = kotlin().filter { it.name.startsWith("RoomLook") }.joinToString("\n") { it.readText() }
    assertFalse("preferences are exported and synced", "getSharedPreferences" in mine)
    assertFalse(Regex("\\bSettingSpec\\b|\\bBoolSpec\\b|MqttPublisher|ServerSocket").containsMatchIn(mine))
  }

  @Test fun aPictureLeavesOnlyThroughItsRequest() {
    val calls = Regex("(?<!socket\\?|webSocket)\\.send\\(|::send\\b")
    val callers = kotlin().filter { it.name.startsWith("RoomLook") && it.name != "RoomLookSender.kt" }
        .filter { calls.containsMatchIn(it.readText()) }.map { it.name }
    assertEquals("the picture screen, through its request", setOf("RoomLookActivity.kt", "RoomLookOnPress.kt"), callers.toSet())
    val screen = File(sources, "RoomLookActivity.kt").readText() + File(sources, "RoomLookScreens.kt").readText()
    assertFalse(Regex("FileOutputStream|openFileOutput|cacheDir|filesDir|MediaStore|writeBytes|HttpURLConnection").containsMatchIn(screen))
    assertTrue("FLAG_SECURE comes before anything is drawn",
        screen.indexOf("FLAG_SECURE") in 0 until screen.indexOf("setContent {"))
  }

  @Test fun theChosenFrameIsWipedHoweverItsWorkEnds() {
    val keep = File(sources, "RoomLookActivity.kt").readText().substringAfter("private fun keep(").substringBefore("\n  }")
    assertTrue("launchThenWipe(Dispatchers.IO, wipe = { frame.wipe() })" in keep)
    val compress = File(sources, "RoomLookActivity.kt").readText().substringAfter("private fun compress(").substringBefore("\n  }\n\n")
    assertTrue("not kept during a post", "finally {\n    frame.wipe()" in compress)
  }

  @Test fun anUnpairedPortalDoesNothingAtStart() {
    val app = File(sources, "ImmortalApp.kt").readText()
    assertEquals(listOf("RoomLookPortal.afterStart(this)"), Regex("RoomLook[A-Z]\\w*[^\\n}]*\\)").findAll(app).map { it.value }.toList())
    val portal = File(sources, "RoomLookPortal.kt").readText()
    val start = portal.substringAfter("fun afterStart(").substringBefore("\n  }")
    assertTrue(start.indexOf("if (!RoomLookStore.exists(context)) return") in 0 until start.indexOf("parts(context)"))
    assertEquals("listens only after the gate's yes", 1, Regex("\\.listen\\(\\)").findAll(portal).count())
    val allow = portal.substringAfter("fun allow(").substringBefore("\n  }")
    assertTrue(allow.indexOf("?.let { return it }") in 0 until allow.indexOf("p.listen()"))
  }

  @Test fun theLampAsksOnlyWhetherACardIsUp() {
    val lamp = File(sources, "LampActivity.kt").readText()
    assertEquals(listOf("RoomLookCover.household.showing()"),
        Regex("(RoomLook|room_look|room\\.look)[^\\n}]*").findAll(lamp).map { it.value.trim() }.toList())
  }

  @Test fun aPressNeverWakesOrBrightensThePortal() {
    val mine = kotlin().filter { it.name.startsWith("RoomLook") }.joinToString("\n") { it.readText() }
    assertFalse(Regex("ScreenControl|WakeLock|setTurnScreenOn|setShowWhenLocked|FLAG_TURN_SCREEN_ON|FLAG_SHOW_WHEN_LOCKED|" +
        "screenBrightness = |ACQUIRE_CAUSES_WAKEUP").containsMatchIn(mine))
  }

  @Test fun onlyAPressMakesTheScreensaverHandOver() {
    fun naming(call: String) = kotlin().filter { call in it.readText() }.map { it.name }.toSet()
    assertEquals(setOf("PhotoDreamService.kt", "RoomLookOverDream.kt"), naming("handOverForPress("))
    assertEquals(setOf("PhotoDreamService.kt", "RoomLookOverDream.kt"), naming("giveUpHandover("))
    assertEquals(setOf("DreamHandover.kt", "DreamHandoverPolicy.kt", "PhotoDreamService.kt"), naming("decideForPress("))
    assertEquals(setOf("RoomLookOverDream.kt", "RoomLookOnPress.kt"), naming("RoomLookDreamScreen("))
    assertEquals(setOf("RoomLookOnPress.kt"), naming(".madeWay("))
    val answer = File(sources, "RoomLookOnPress.kt").readText().substringAfter("private suspend fun answer() {").substringBefore("\n  }\n")
    assertTrue("today's path runs whole, afterwards", answer.trimStart().startsWith("if (!overDream.madeWay()) return\n"))
    assertTrue("begin(gate, RoomLookStore.now(app), facts," in answer)
    val portal = File(sources, "RoomLookOverDream.kt").readText()
    listOf("RoomLookOverDream.clear(view(), RoomLookHome::free)", "RoomLookOverDream.arrived(view())",
        "dreamWindow = ImmortalDreamNavigation.showing() != null,", "dreamReported = HearthpaneWake.dreaming(),",
        "screen = front?.javaClass,", "finishing = front?.isFinishing == true,", "focused = front?.hasWindowFocus() == true,",
        "owned = ScreenOwner.ownsScreen(),", "card = RoomLookCover.household.showing())").forEach { assertTrue(it, it in portal) }
    // The start of the photo screen asks for no light either; the one lock there only keeps a lit screen lit.
    val handover = File(sources, "DreamHandover.kt").readText()
    assertFalse(Regex("ACQUIRE_CAUSES_WAKEUP|ScreenControl|TURN_SCREEN_ON").containsMatchIn(handover))
  }

  /** The photo screen may not hold the screen itself, so the handover does until the picture screen, which does. */
  @Test fun aLitScreenStaysLitUntilThePictureScreenKeepsIt() {
    assertTrue(DreamHandoverTiming.PRESS_WAKE_BRIDGE_MS >= RoomLookOverDream.WAIT_MS + RoomLookPass.VALID_MS)
    assertTrue("no longer than a short screen timeout", DreamHandoverTiming.PRESS_WAKE_BRIDGE_MS <= 15_000L)
    val dream = File(sources, "PhotoDreamService.kt").readText()
    val press = dream.substringAfter("fun handOverForPress(").substringBefore("\n  }\n")
    assertTrue("wakeBridgeMs = DreamHandoverTiming.PRESS_WAKE_BRIDGE_MS" in press)
    assertEquals("for a press only", 1, Regex("PRESS_WAKE_BRIDGE_MS").findAll(dream).count())
    assertTrue("?.acquire(wakeBridgeMs)" in File(sources, "DreamHandover.kt").readText())
    val screen = File(sources, "RoomLookScreens.kt").readText().substringAfter("internal fun RoomLookScreen(")
    assertTrue(screen.indexOf("KeepInteractiveScreenAwake()") in 0 until screen.indexOf("CaptureFrame("))
  }

  /** A new screen is refused until someone decides otherwise, here and in [RoomLookFront.MAY_COVER]. */
  @Test fun aPressMayCoverTwoScreensOnly() {
    assertEquals(setOf("HomeActivity", "PhotoFramePreviewActivity"), RoomLookFront.MAY_COVER.map { it.simpleName }.toSet())
    val press = File(sources, "RoomLookOnPress.kt").readText()
    assertTrue("val free = mayCover(activity.javaClass, RoomLookHome::free) &&" in press)
    val open = press.substringAfter("private fun open(").substringBefore("\n  }\n")
    assertTrue("looked at again before it opens", open.indexOf("!RoomLookFront.of(from).inFront") in 0 until open.indexOf(".give("))
  }

  /** Everything Home remembers is either looked at before a picture or known to leave nothing open. */
  @Test fun homeTellsAboutEverythingThatOpensOnIt() {
    val home = File(sources, "HomeLauncherScreen.kt").readText().substringAfter("fun LauncherScreen(").substringBefore("\n}\n")
    val remembered = Regex("\\bva[lr] (\\w+)(?:: [^=\\n]+)? (?:=|by) [^\\n]*(?:mutable\\w*StateOf|HomeAddFlowState\\(|rememberSaveable)")
        .findAll(home).map { it.groupValues[1] }.toSet()
    val answer = home.substringAfter("RoomLookHomeReport {").substringBefore("\n  }\n")
    val nothingOpen = setOf("musicCovered", "musicTabsCovered", "homeShownOverMusic", "musicClosing", "musicResume", // Music's own steps
        "ccHomeRevealed", "ccClosing", "ssHomeRevealed", "ssClosing", "appsSearchRequest", "toolsLibraryRequest",
        "searchApplyError", "search", // inside a dialog that is looked at
        "settings", "welcome", "room", "use24", "assignments", "order",
        "whoSheet") // a dialog window: Home loses the focus
    val looked = remembered.filter { Regex("\\b$it\\b").containsMatchIn(answer) }.toSet()
    assertEquals(setOf("editMode", "showLibrary", "addFlow", "musicLayoutState", "ccShown", "ssShown", "showSearch", "pendingSetting",
        "showPair", "showSleep", "appMenu", "pending"), looked)
    assertEquals("new on Home: does it open something?", nothingOpen, remembered - looked)
  }

  @Test fun onlySettingsAndAPressStartTheScreen() {
    val starts = kotlin().filter { "RoomLookActivity::class" in it.readText() }.map { it.name }
    assertEquals(setOf("RoomLookSettings.kt", "RoomLookOnPress.kt"), starts.toSet())
    val gives = kotlin().filter { "RoomLookPass.shared.give(" in it.readText() }.map { it.name }
    assertEquals(setOf("RoomLookPortal.kt", "RoomLookOnPress.kt"), gives.toSet())
    val press = File(sources, "RoomLookOnPress.kt").readText()
    assertTrue("only after the gate's yes", "is RoomLookStart.Go -> withContext(Dispatchers.Main) { open(" in press)
    val row = File(sources, "RoomLookSettings.kt").readText().substringAfter("NavRow(RoomLookCopy.TRY,").substringBefore("\n    }\n")
    assertTrue("one tap, one screen", row.indexOf("if (tap.starts(") in 0 until row.indexOf("tryHere("))
    val rows = File(sources, "SettingsBlocks.kt").readText()
    assertFalse("search doesn't list it", "picture here" in rows || "ask for a picture" in rows)
  }

  @Test fun everyWayOutOfTheScreenFinishesTheRequest() {
    val screen = File(sources, "RoomLookActivity.kt").readText()
    assertTrue("ask?.finished()" in screen.substringAfter("override fun onDestroy()").substringBefore("\n  }"))
    assertTrue("lostFront()" in screen.substringAfter("override fun onPause()").substringBefore("\n  }"))
    assertTrue("else lostFront()" in screen.substringAfter("override fun onWindowFocusChanged(").substringBefore("\n  }"))
    assertTrue("RoomLookSession(SystemClock.elapsedRealtime(), current::finished)" in screen)
  }

  @Test fun aPermissionIsNeverWrittenDown() {
    val gate = RoomLookGate(repository())
    val store = MemoryStore()
    val saved = RoomLookGate(repository(store))
    assertNull(saved.pair(pairing, RoomLookFixtures.person))
    val before = store.text
    assertNull(saved.allow(RoomLookTime.ONE_HOUR, at("12:00"), RoomLookFixtures.person, RoomLookFixtures.fine))
    assertEquals(before, store.text)
    assertNull(gate.allowedUntil(at("12:00"), RoomLookFixtures.nights, RoomLookFixtures.zone))
  }

  private companion object {
    const val OLD_HOOK = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"
  }
}
