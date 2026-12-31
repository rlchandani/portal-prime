/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.GuestSetupStep.BASICS
import com.immortal.launcher.GuestSetupStep.FINISH
import com.immortal.launcher.GuestSetupStep.NETWORK
import com.immortal.launcher.GuestSetupStep.PASSWORD
import com.immortal.launcher.GuestSetupStep.WELCOME
import com.immortal.launcher.GuestWifi.Security
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuestSetupDraftTest {
  private val fresh = GuestSetupDraft.from(GuestConfig.Settings(), password = "", doorCode = "")
  private val home = GuestNetworks.Nearby("Home", Security.WPA, -50, connected = true)

  @Test fun freshSetupStartsAtTheNetworkWithTheDefaultWelcome() {
    assertEquals(NETWORK, fresh.step)
    assertEquals(GuestBasics.DEFAULT_WELCOME, fresh.settings.welcome)
    assertEquals("Choose your Wi-Fi network.", fresh.problem(NETWORK))
  }

  @Test fun pickingANetworkFillsNameAndSecurity() {
    val d = fresh.pick(home.copy(security = Security.SAE))
    assertEquals("Home", d.settings.ssid)
    assertEquals("sae", d.settings.security)
    assertFalse(d.settings.hiddenNetwork)
    assertNull(d.problem(NETWORK))
  }

  @Test fun openNetworksSkipThePasswordStep() {
    val open = fresh.pick(home.copy(security = Security.NONE))
    assertEquals(listOf(NETWORK, BASICS, WELCOME, FINISH), open.steps)
    assertEquals(BASICS, open.next().step)
    assertEquals(NETWORK, open.next().back().step)
    assertEquals(listOf(NETWORK, PASSWORD, BASICS, WELCOME, FINISH), fresh.pick(home).steps)
  }

  @Test fun nextIsBlockedUntilTheStepIsComplete() {
    assertEquals(NETWORK, fresh.next().step)
    val d = fresh.pick(home).next()
    assertEquals(PASSWORD, d.step)
    assertEquals("Add the Wi-Fi password.", d.problem(PASSWORD))
    assertEquals(PASSWORD, d.next().step)
    assertEquals("Wi-Fi passwords have at least 8 characters.", d.withPassword("short").problem(PASSWORD))
    assertEquals(BASICS, d.withPassword("long enough").next().step)
  }

  @Test fun wepAllowsShortKeys() = assertNull(fresh.pick(home.copy(security = Security.WEP)).withPassword("abcde").problem(PASSWORD))

  @Test fun manualEntryIsTheOnlyTypedNetwork() {
    val d = fresh.manual(" Attic ", Security.WEP, hidden = true)
    assertEquals("Attic", d.settings.ssid)
    assertEquals("Attic", d.save().settings.ssid)
    assertEquals("wep", d.settings.security)
    assertTrue(d.settings.hiddenNetwork)
  }

  /** As the field does it: each key is added to the text the field shows. */
  private fun GuestSetupDraft.type(text: String): GuestSetupDraft =
      text.fold(this) { d, key -> d.manual(d.networkName + key, d.settings.wifiSecurity, d.settings.hiddenNetwork) }

  @Test fun aNameWithASpaceCanBeTyped() {
    val d = fresh.type("My Home")
    assertEquals("My Home", d.networkName)
    assertEquals("My Home", d.save().settings.ssid)
    assertNull(d.problem(NETWORK))
  }

  @Test fun spacesAtTheEndsStayInTheFieldButAreNotSaved() {
    val d = fresh.type(" My Home ")
    assertEquals(" My Home ", d.networkName)
    assertEquals("the preview's QR code reads this", "My Home", d.settings.ssid)
    assertEquals("My Home", d.save().settings.ssid)
  }

  @Test fun changingTheSecurityWhileTypingKeepsTheSpace() {
    val d = fresh.type("My ")
    assertEquals("My Home", d.manual(d.networkName, Security.SAE, hidden = true).type("Home").networkName)
  }

  @Test fun aNameOfOnlySpacesIsNoName() {
    val d = fresh.type("   ")
    assertEquals("   ", d.networkName)
    assertEquals("Choose your Wi-Fi network.", d.problem(NETWORK))
    assertEquals("My", d.type("My").save().settings.ssid)
  }

  @Test fun aNameHasAtMost32BytesNotCountingSpacesAtItsEnds() {
    assertNull(fresh.type("a".repeat(32) + " ").problem(NETWORK))
    assertNull(fresh.type("\u00e9".repeat(16)).problem(NETWORK))
    for (long in listOf("a".repeat(33), "\u00e9".repeat(17), "x".repeat(500))) {
      assertEquals("That name is too long for a Wi-Fi network.", fresh.type(long).problem(NETWORK))
    }
  }

  @Test fun aSpaceAfterTheSavedNameIsNotAnotherNetwork() {
    val d = stored.type(" ")
    assertNull("its password isn't written again", d.save().password)
    assertEquals(d.save().loaded, d.save().settings)
    assertEquals("typing goes on after a phone saved the card", "Home 2", d.refreshed(card()).type("2").networkName)
  }

  @Test fun theFieldFollowsAnotherNetwork() {
    val d = stored.type(" 2").pick(home.copy(ssid = "Cafe"))
    assertEquals("Cafe", d.networkName)
    val phone = stored.type(" ").refreshed(card(settings = GuestConfig.Settings(ssid = "Attic")))
    assertEquals("Attic", phone.networkName)
  }

  @Test fun presetsToggleAndNotesAddRemove() {
    val d = fresh.togglePreset("pets").togglePreset("shoes_off").togglePreset("pets")
    assertEquals("shoes_off", d.settings.goodToKnow)
    val n = d.addNote("  Bins out Tuesday ").addNote("").addNote("Bins out Tuesday")
    assertEquals(listOf("Bins out Tuesday"), n.settings.notes)
    assertEquals(emptyList<String>(), n.removeNote("Bins out Tuesday").settings.notes)
  }

  @Test fun doorCodeNeedsFourToEightDigitsWhenOn() {
    val on = fresh.withDoorCode(on = true, code = "12")
    assertEquals("Door codes are 4 to 8 digits.", on.problem(BASICS))
    assertNull(on.withDoorCode(on = true, code = "4821").problem(BASICS))
    assertNull(on.withDoorCode(on = false, code = "12").problem(BASICS))
    assertEquals("48219999", fresh.withDoorCode(true, "48-21x9999999").doorCode)
  }

  @Test fun aMigratedFreeTextDoorCodeIsKeptUntilReplaced() {
    val legacy = GuestSetupDraft.from(GuestConfig.Settings(), "", doorCode = "4821#")
    assertTrue(legacy.doorCodeOn)
    assertNull(legacy.problem(BASICS))
    assertNull(legacy.save().doorCode)
  }

  @Test fun saveOnlyWritesChangedSecrets() {
    val saved = GuestSetupDraft.from(GuestConfig.Settings(ssid = "Home"), password = "hunter22", doorCode = "4821")
    assertNull(saved.save().password)
    assertNull(saved.save().doorCode)
    assertEquals("new-pass-1", saved.withPassword("new-pass-1").save().password)
    assertEquals("", saved.withDoorCode(on = false, code = "4821").save().doorCode)
    assertEquals("1234", saved.withDoorCode(on = true, code = "1234").save().doorCode)
  }

  private fun GuestSetupDraft.saved(passwordOk: Boolean = true, doorCodeOk: Boolean = true,
      stored: (GuestConfig.Settings) -> GuestConfig.Settings = { it }): GuestSetupDraft =
      save().let { afterSave(it, GuestSetupResult(stored(it.settings), passwordOk, doorCodeOk)) }

  @Test fun aDoorCodeAddedAndRemovedInOneVisitIsCleared() {
    val added = fresh.pick(home).withPassword("password-a").withDoorCode(true, "4821")
    assertEquals("4821", added.save().doorCode)
    val again = added.saved()
    assertNull("nothing to write yet", again.save().doorCode)
    assertNull(again.save().password)
    assertEquals("", again.withDoorCode(false, "4821").save().doorCode)
  }

  @Test fun choosingAnOpenNetworkClearsThePasswordAndAnUnreadableSecretIsLeftAlone() {
    assertNull(fresh.save().doorCode)
    assertEquals("", fresh.pick(home.copy(security = Security.NONE)).save().password)
    val unreadable = GuestSetupDraft.from(GuestConfig.Settings(ssid = "Home"), "", "",
        GuestSecret.Stored.Unreadable, GuestSecret.Stored.Unreadable)
    assertNull("nobody touched it", unreadable.save().doorCode)
    assertNull(unreadable.save().password)
    assertEquals("turned on and off again", "", unreadable.withDoorCode(true, "").withDoorCode(false, "").save().doorCode)
    assertFalse("a password is needed and unknown, so it must be typed", unreadable.canFinish)
    assertTrue(unreadable.unreadable(PASSWORD)!!.contains("can't be read"))
    assertTrue(unreadable.unreadable(BASICS)!!.contains("can't be read"))
    assertNull(fresh.unreadable(PASSWORD))
    assertNull(fresh.unreadable(BASICS))
    assertEquals("password-a", unreadable.withPassword("password-a").save().password)
  }

  @Test fun goingBackToTheFirstPasswordAfterASaveWritesItAgain() {
    val start = GuestSetupDraft.from(GuestConfig.Settings(ssid = "Home"), password = "password-a", doorCode = "")
    assertEquals("password-a", start.withPassword("password-b").saved().withPassword("password-a").save().password)
  }

  @Test fun aSecretThatFailedToSaveStaysUnsavedWhateverItBecomes() {
    val start = GuestSetupDraft.from(GuestConfig.Settings(ssid = "Home"), password = "password-a", doorCode = "4821")
    val failed = start.withPassword("password-b").withDoorCode(false, "4821").saved(passwordOk = false, doorCodeOk = false)
    assertEquals("password-b", failed.save().password)
    assertEquals("the first password is written too", "password-a", failed.withPassword("password-a").save().password)
    assertEquals("", failed.save().doorCode)
    assertEquals("4821", failed.withDoorCode(true, "4821").save().doorCode)
  }

  @Test fun oneFailedSecretDoesNotMarkTheOther() {
    val half = fresh.pick(home).withPassword("password-b").withDoorCode(true, "4821").saved(doorCodeOk = false)
    assertNull(half.save().password)
    assertEquals("4821", half.save().doorCode)
  }

  @Test fun aSettingChangedBackAfterAFailedSaveIsStillAChange() {
    val start = GuestSetupDraft.from(GuestConfig.Settings(ssid = "Home"), password = "password-a", doorCode = "")
    val failed = start.withHidePassword(false).withDoorCode(true, "4821").saved(doorCodeOk = false)
    val plan = failed.withHidePassword(true).save()
    assertFalse("stored: shown", plan.loaded.hidePassword)
    assertTrue("asked: hidden", plan.settings.hidePassword)
  }

  @Test fun aPhonesChangeToAnUntouchedFieldSurvivesASaveThatFailedOrNot() {
    for (ok in listOf(true, false)) {
      val after = fresh.pick(home).withPassword("password-a").withDoorCode(true, "4821").withWelcome("Hi there")
          .saved(doorCodeOk = ok) { it.copy(checkout = "10:00") }
      assertEquals("10:00", after.settings.checkout)
      assertEquals("Hi there", after.settings.welcome)
      val next = after.withHidePassword(false).save()
      assertEquals("not written again", next.loaded.checkout, next.settings.checkout)
    }
  }

  @Test fun anEditMadeWhileSavingIsKept() {
    val before = fresh.pick(home).withPassword("password-a")
    val plan = before.save()
    val after = before.withWelcome("Later").afterSave(plan, GuestSetupResult(plan.settings, passwordOk = true, doorCodeOk = true))
    assertEquals("Later", after.settings.welcome)
    assertEquals("Later", after.save().settings.welcome)
    assertFalse(after.save().loaded.welcome == "Later")
  }

  // --- A phone saves the card while the setup is open --------------------------

  private val stored = GuestSetupDraft.from(GuestConfig.Settings(ssid = "Home", welcome = "Hi"), "password-a", "4821")
  private fun card(password: String = "password-a", doorCode: String = "4821", settings: GuestConfig.Settings =
      GuestConfig.Settings(ssid = "Home", welcome = "Hi")) = GuestCardContent(settings, password, doorCode, use24 = false)

  @Test fun aPhonesSaveShowsInTheOpenSetup() {
    val d = stored.refreshed(card("password-p", "9999", GuestConfig.Settings(ssid = "Attic", welcome = "Hello", checkout = "10:00")))
    assertEquals(listOf("Attic", "Hello", "10:00"), d.settings.run { listOf(ssid, welcome, checkout) })
    assertEquals("password-p", d.password)
    assertEquals("9999", d.doorCode)
    assertNull("nothing to write back", d.save().password)
    assertNull(d.save().doorCode)
    assertEquals(d.save().loaded, d.save().settings)
    assertFalse(stored.refreshed(card(doorCode = "")).doorCodeOn)
    assertTrue(fresh.refreshed(card()).doorCodeOn)
  }

  @Test fun aPhonesSaveNeverReplacesWhatIsBeingEntered() {
    val typing = stored.withWelcome("Welcome, dear gue").withPassword("pass").withDoorCode(true, "12")
    val d = typing.refreshed(card("password-p", "9999", GuestConfig.Settings(ssid = "Home", welcome = "Hello", checkout = "10:00")))
    assertEquals("Welcome, dear gue", d.settings.welcome)
    assertEquals("pass", d.password)
    assertEquals("12", d.doorCode)
    assertEquals("the rest follows", "10:00", d.settings.checkout)
    assertEquals("going back to the old one is a change now", "password-a", d.withPassword("password-a").save().password)
    val on = fresh.withDoorCode(true, "")
    assertEquals("just turned on, nothing typed yet", "", on.refreshed(card()).doorCode)
    assertFalse("just turned off", stored.withDoorCode(false, "4821").refreshed(card(doorCode = "9999")).doorCodeOn)
  }

  @Test fun aCodeThatFailedToGoAwayIsNotTurnedBackOn() {
    val failed = stored.withDoorCode(false, "4821").saved(doorCodeOk = false).refreshed(card())
    assertFalse(failed.doorCodeOn)
    assertEquals("", failed.save().doorCode)
    assertEquals("password-b", stored.withPassword("password-b").saved(passwordOk = false).refreshed(card()).save().password)
  }

  @Test fun aSecretRemovedHereFollowsThePhoneAfterwards() {
    val open = stored.pick(home.copy(ssid = "Cafe", security = Security.NONE)).withDoorCode(false, "4821").saved()
    assertEquals("gone from the page too", "", open.password)
    val d = open.refreshed(card("password-p", "9999"))
    assertEquals("password-p", d.password)
    assertEquals("9999", d.doorCode)
    assertTrue(d.doorCodeOn)
    assertNull(d.save().password)
    assertNull(d.save().doorCode)
  }

  @Test fun aPasswordTypedForANewNetworkWhileTheOldOneIsClearedIsKept() {
    val open = stored.pick(home.copy(ssid = "Cafe", security = Security.NONE))
    val plan = open.save()
    val d = open.pick(home.copy(ssid = "Attic")).withPassword("password-n")
        .afterSave(plan, GuestSetupResult(plan.settings, passwordOk = true, doorCodeOk = true))
    assertEquals("Attic", d.settings.ssid)
    assertEquals("password-n", d.save().password)
  }

  @Test fun aNetworkChosenHereIsNeverMixedWithAPhones() {
    val attic = GuestConfig.Settings(ssid = "Attic", security = Security.NONE.wire, hiddenNetwork = true, welcome = "Hello")
    val picked = stored.pick(home.copy(ssid = "Cafe")).refreshed(card("", settings = attic))
    assertEquals(listOf("Cafe", Security.WPA.wire, false), picked.settings.run { listOf(ssid, security, hiddenNetwork) })
    assertEquals("the rest follows", "Hello", picked.settings.welcome)
    assertEquals("written with its network", "password-a", picked.save().password)
    val typed = stored.withPassword("password-b").refreshed(card("", settings = attic))
    assertEquals("a password typed for Home stays with Home", listOf("Home", Security.WPA.wire), typed.settings.run { listOf(ssid, security) })
    assertEquals("password-b", typed.save().password)
    assertEquals("Attic", stored.withWelcome("Mine").refreshed(card("", settings = attic)).settings.ssid)
  }

  @Test fun anotherNetworkTakesThePasswordShownWithItEvenIfItLooksStored() {
    val cafe = stored.pick(home.copy(ssid = "Cafe"))
    assertEquals("a phone may have replaced it unseen", "password-a", cafe.save().password)
    assertNull("written once", cafe.saved().save().password)
    val unreadable = GuestSetupDraft.from(GuestConfig.Settings(ssid = "Home"), "", "", GuestSecret.Stored.Unreadable)
        .pick(home.copy(ssid = "Cafe"))
    assertFalse("nothing to write it with", unreadable.canFinish)
    assertNull("and an empty one is never a removal", unreadable.save().password)
  }

  @Test fun theSameNetworkFollowsAPhonesNewerPasswordUnlessOneWasTyped() {
    val hidden = stored.manual("Home", Security.SAE, hidden = true)
    assertNull("nor written over before the page knows it", hidden.save().password)
    val d = hidden.refreshed(card("password-p"))
    assertEquals("password-p", d.password)
    assertEquals(listOf(Security.SAE.wire, true), d.settings.run { listOf(security, hiddenNetwork) })
    assertNull(d.save().password)
    assertEquals("password-b", hidden.withPassword("password-b").refreshed(card("password-p")).save().password)
  }

  @Test fun goingBackToTheOldNetworkWhileItsPasswordIsClearedWritesItAgain() {
    val open = stored.pick(home.copy(security = Security.NONE))
    val plan = open.save()
    val d = open.pick(home).afterSave(plan, GuestSetupResult(plan.settings, passwordOk = true, doorCodeOk = true))
    assertEquals("password-a", d.save().password)
  }

  @Test fun aChangedNetworkIsWrittenWhole() {
    val plan = stored.pick(home.copy(ssid = "Cafe")).save()
    assertEquals(setOf("ssid", "security", "hiddenNetwork"), guestSettingsToWrite(plan).keys().asSequence().toSet())
    assertEquals("a new password goes with the network it was typed for", setOf("ssid", "security", "hiddenNetwork"),
        guestSettingsToWrite(stored.withPassword("password-b").save()).keys().asSequence().toSet())
    assertEquals(setOf("welcome"), guestSettingsToWrite(stored.withWelcome("Mine").save()).keys().asSequence().toSet())
  }

  @Test fun anUnreadableSecretFollowsAPhonesNewOne() {
    val unreadable = GuestSetupDraft.from(GuestConfig.Settings(ssid = "Home"), "", "",
        GuestSecret.Stored.Unreadable, GuestSecret.Stored.Unreadable)
    val d = unreadable.refreshed(card("password-p", "9999"))
    assertEquals("password-p", d.password)
    assertTrue(d.doorCodeOn)
    assertEquals("9999", d.doorCode)
    assertNull(d.save().password)
    assertNull(d.save().doorCode)
  }

  @Test fun anUntouchedSecretIsNotDeletedByASaveThatBeatsTheRefresh() {
    val openCard = GuestSetupDraft.from(GuestConfig.Settings(ssid = "Cafe", security = Security.NONE.wire), "", "")
    val plan = openCard.withWelcome("Mine").save()
    assertNull(plan.password)
    assertNull(plan.doorCode)
  }

  @Test fun aPasswordStepThatIsNoLongerNeededIsLeft() {
    val d = stored.goTo(PASSWORD).refreshed(card(settings = GuestConfig.Settings(ssid = "Cafe", security = Security.NONE.wire)))
    assertEquals(NETWORK, d.step)
    assertEquals(BASICS, stored.goTo(BASICS).refreshed(card()).step)
  }

  @Test fun thePageSaysWhatIsNotSaved() {
    val on = fresh.pick(home).withPassword("password-a").withDoorCode(true, "4821").save()
    val off = fresh.pick(home).withPassword("password-a").save()
    fun problem(plan: GuestSetupSave, password: Boolean, door: Boolean) = GuestSetupResult(plan.settings, password, door).problem(plan)
    assertNull(problem(on, password = true, door = true))
    assertTrue(problem(on, password = true, door = false)!!.startsWith("The door code isn't saved."))
    assertTrue(problem(off, password = true, door = false)!!.contains("couldn't be removed"))
    assertTrue(problem(on, password = false, door = false)!!.startsWith("The Wi-Fi password isn't saved. The door code"))
  }

  @Test fun switchingToAnOpenNetworkClearsTheStoredPassword() {
    val saved = GuestSetupDraft.from(GuestConfig.Settings(ssid = "Home"), password = "hunter22", doorCode = "")
    assertEquals("", saved.pick(home.copy(ssid = "Cafe", security = Security.NONE)).save().password)
  }

  @Test fun welcomeIsCappedAndSamplesReplaceIt() {
    assertEquals(GuestBasics.MAX_WELCOME, fresh.withWelcome("w".repeat(200)).settings.welcome.length)
    assertEquals(GuestBasics.WELCOME_SAMPLES[2], fresh.withWelcome(GuestBasics.WELCOME_SAMPLES[2]).settings.welcome)
  }

  @Test fun finishNeedsEveryStepComplete() {
    assertFalse(fresh.canFinish)
    assertTrue(fresh.pick(home).withPassword("long enough").canFinish)
    assertTrue(fresh.pick(home.copy(security = Security.NONE)).canFinish)
  }

  @Test fun toStringNeverShowsSecrets() {
    val s = GuestSetupDraft.from(GuestConfig.Settings(), "hunter22", "4821").toString()
    assertFalse(s.contains("hunter22"))
    assertFalse(s.contains("4821"))
  }
}
