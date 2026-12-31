/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.GuestWifi.Security

internal enum class GuestSetupStep(val title: String) {
  NETWORK("Wi-Fi network"),
  PASSWORD("Password"),
  BASICS("House basics"),
  WELCOME("Welcome message"),
  FINISH("Preview & finish"),
}

/**
 * What "Looks good" writes: the settings that differ from [loaded] (a phone may have changed the others meanwhile),
 * and the secrets; a null secret is left as it is, "" clears it.
 */
internal class GuestSetupSave(val settings: GuestConfig.Settings, val password: String?, val doorCode: String?,
    val loaded: GuestConfig.Settings) {
  override fun toString() = "GuestSetupSave(password=${password != null}, doorCode=${doorCode != null})"
}

/** How a save went: [settings] as stored now, and whether each secret was written (true when there was nothing to write). */
internal class GuestSetupResult(val settings: GuestConfig.Settings, val passwordOk: Boolean, val doorCodeOk: Boolean) {
  val ok: Boolean get() = passwordOk && doorCodeOk

  /** What is still not saved, or null. */
  fun problem(plan: GuestSetupSave): String? = listOfNotNull(
      when {
        passwordOk -> null
        plan.password.isNullOrEmpty() -> "The old Wi-Fi password couldn't be removed."
        else -> "The Wi-Fi password isn't saved."
      },
      when {
        doorCodeOk -> null
        plan.doorCode.isNullOrEmpty() -> "The door code couldn't be removed, so guests may still see it."
        else -> "The door code isn't saved."
      },
  ).takeIf { it.isNotEmpty() }?.joinToString(" ", postfix = " Tap Looks good to try again.")
}

/**
 * The guest setup flow's immutable draft: every edit returns a new draft, nothing is written
 * until [save]. Holds the secrets in memory only while the flow is open; [toString] hides them.
 */
internal data class GuestSetupDraft(
    val settings: GuestConfig.Settings,
    val password: String,
    val doorCodeOn: Boolean,
    val doorCode: String,
    val step: GuestSetupStep,
    private val savedPassword: GuestSecret.Stored,
    private val savedDoorCode: GuestSecret.Stored,
    private val savedSettings: GuestConfig.Settings = settings,
    /** Edited here, or its last write failed: only then may a save write or clear the secret. */
    private val passwordTouched: Boolean = false,
    private val doorCodeTouched: Boolean = false,
    /** The network name as typed, for the field only: "My " on the way to "My Home". */
    private val typedName: String = "",
) {
  /**
   * What the name field shows. [settings] has the name that is saved and goes into the QR code, without spaces at its
   * ends: a Wi-Fi name may have them, but nobody can see them here and a keyboard adds one after a suggested word.
   */
  val networkName: String get() = typedName.takeIf { it.trim() == settings.ssid } ?: settings.ssid

  val steps: List<GuestSetupStep>
    get() = GuestSetupStep.entries.filter { it != GuestSetupStep.PASSWORD || settings.wifiSecurity.needsPassword }

  val canFinish: Boolean get() = steps.all { problem(it) == null }

  /** An older free-text code ("4821#") stays valid until someone types a new one. */
  private val keepsSavedDoorCode: Boolean get() = doorCode == savedDoorCodeText

  private val savedDoorCodeText: String? get() = (savedDoorCode as? GuestSecret.Stored.Value)?.text

  /** Said at the top of the step whose saved secret couldn't be read; blank is not what was stored. */
  fun unreadable(step: GuestSetupStep): String? = when {
    step == GuestSetupStep.PASSWORD && savedPassword == GuestSecret.Stored.Unreadable && password.isEmpty() ->
      "The saved password can't be read. Type it again."
    step == GuestSetupStep.BASICS && savedDoorCode == GuestSecret.Stored.Unreadable && !doorCodeOn ->
      if (doorCodeTouched) "The saved door code can't be read. Saving removes it."
      else "The saved door code can't be read. Type a new one, or leave it as it is."
    else -> null
  }

  /** Why [step] can't be left yet, or null. */
  fun problem(step: GuestSetupStep): String? = when (step) {
    GuestSetupStep.NETWORK -> when {
      settings.ssid.isBlank() -> "Choose your Wi-Fi network."
      settings.ssid.toByteArray(Charsets.UTF_8).size > MAX_SSID_BYTES -> "That name is too long for a Wi-Fi network."
      else -> null
    }
    GuestSetupStep.PASSWORD -> passwordProblem()
    GuestSetupStep.BASICS -> "Door codes are 4 to 8 digits.".takeIf { doorCodeOn && !keepsSavedDoorCode && !GuestDoorCode.isValid(doorCode) }
    GuestSetupStep.WELCOME, GuestSetupStep.FINISH -> null
  }

  private fun passwordProblem(): String? {
    val security = settings.wifiSecurity
    return when {
      !security.needsPassword -> null
      password.isEmpty() -> "Add the Wi-Fi password."
      !GuestPasswordStore.isValid(password) -> "That password is too long."
      security != Security.WEP && password.length < MIN_WPA -> "Wi-Fi passwords have at least $MIN_WPA characters."
      else -> null
    }
  }

  fun next(): GuestSetupDraft {
    if (problem(step) != null) return this
    return copy(step = steps.getOrElse(steps.indexOf(step) + 1) { step })
  }

  fun back(): GuestSetupDraft = copy(step = steps.getOrElse(steps.indexOf(step) - 1) { step })

  /** Jumping is allowed backwards, or forwards over completed steps. */
  fun goTo(target: GuestSetupStep): GuestSetupDraft {
    val before = steps.takeWhile { it != target }
    return if (target in steps && before.all { problem(it) == null }) copy(step = target) else this
  }

  fun pick(network: GuestNetworks.Nearby) = manual(network.ssid, network.security, hidden = false)

  fun manual(ssid: String, security: Security, hidden: Boolean): GuestSetupDraft {
    val typed = ssid.take(GuestConfig.MAX_TEXT)
    return copy(settings = settings.copy(ssid = typed.trim(), security = security.wire, hiddenNetwork = hidden), typedName = typed)
  }

  fun withPassword(value: String): GuestSetupDraft {
    val text = value.filterNot { it.isISOControl() }.take(GuestPasswordStore.MAX_LENGTH)
    return copy(password = text, passwordTouched = GuestSecret.Stored.of(text) != savedPassword)
  }

  fun withHidePassword(on: Boolean) = copy(settings = settings.copy(hidePassword = on))

  fun withCheckout(value: String) = if (GuestBasics.isValidCheckout(value)) copy(settings = settings.copy(checkout = value)) else this

  fun togglePreset(id: String): GuestSetupDraft {
    val chosen = GuestBasics.decodePresets(settings.goodToKnow)
    val updated = if (id in chosen) chosen - id else chosen + id
    return copy(settings = settings.copy(goodToKnow = GuestBasics.encodePresets(updated)))
  }

  fun addNote(raw: String): GuestSetupDraft {
    val note = GuestBasics.cleanNote(raw)
    if (note.isEmpty()) return this
    return copy(settings = settings.copy(customNotes = GuestBasics.encodeNotes(settings.notes + note)))
  }

  fun removeNote(note: String) = copy(settings = settings.copy(customNotes = GuestBasics.encodeNotes(settings.notes - note)))

  fun withDoorCode(on: Boolean, code: String): GuestSetupDraft {
    val text = if (code == savedDoorCodeText) code else GuestDoorCode.clean(code)
    return copy(doorCodeOn = on, doorCode = text, doorCodeTouched = !isDoorCode(savedDoorCode, on, text))
  }

  private fun isDoorCode(stored: GuestSecret.Stored, on: Boolean, code: String): Boolean = when (stored) {
    GuestSecret.Stored.Absent -> !on
    is GuestSecret.Stored.Value -> on && code == stored.text
    GuestSecret.Stored.Unreadable -> false
  }

  fun withContact(id: String) = if (GuestBasics.isValidContact(id)) copy(settings = settings.copy(contact = id)) else this

  fun clearContactName() = copy(settings = settings.copy(contactName = ""))

  fun withWelcome(value: String) = copy(settings = settings.copy(welcome = GuestBasics.cleanWelcome(value)))

  /**
   * A secret nobody touched here is neither written nor cleared: a phone may have set it a moment ago. The password
   * belongs to its network's name, so choosing another name writes it, and choosing an open network clears it. A touched door code
   * that is off is cleared whatever is thought to be stored.
   */
  fun save(): GuestSetupSave {
    val password = when {
      !wifiEdited -> null
      !settings.wifiSecurity.needsPassword -> ""
      // Another network takes the password shown with it, even one that looks stored: a phone may just have changed it.
      passwordTouched || settings.ssid != savedSettings.ssid -> this.password.ifEmpty { null }
      else -> null
    }
    val door = when {
      !doorCodeTouched -> null
      doorCodeOn -> doorCode.takeIf { GuestSecret.Stored.of(it) != savedDoorCode }
      else -> ""
    }
    return GuestSetupSave(settings.copy(welcome = settings.welcome.trim()), password, door, savedSettings)
  }

  /** The network and its password are one choice. */
  private val wifiEdited: Boolean get() = passwordTouched || !GuestSetupMerge.sameNetwork(settings, savedSettings)

  /**
   * The draft after [plan] was written: what is stored now is what the next save compares with, so changing something
   * back is written too. A secret that wasn't stored stays unsaved (its state is unknown, so the next save writes it
   * whatever it is). Settings edited since [plan] stay; the rest follow the stored card, a phone's changes included.
   */
  fun afterSave(plan: GuestSetupSave, result: GuestSetupResult): GuestSetupDraft {
    val nowPassword = stored(plan.password, result.passwordOk, savedPassword)
    val nowDoorCode = stored(plan.doorCode, result.doorCodeOk, savedDoorCode)
    // A password that was cleared is gone from the page too, unless another network was chosen meanwhile.
    val cleared = plan.password == "" && result.passwordOk && !settings.wifiSecurity.needsPassword
    val text = if (cleared) "" else password
    return copy(
        settings = GuestSetupMerge.keepEdits(settings, plan.settings, result.settings),
        savedSettings = result.settings,
        password = text,
        savedPassword = nowPassword,
        savedDoorCode = nowDoorCode,
        // Also when a clear overtook a return to a network that needs the password still shown.
        passwordTouched = !result.passwordOk || ((passwordTouched || plan.password != null) && GuestSecret.Stored.of(text) != nowPassword),
        doorCodeTouched = !result.doorCodeOk || (doorCodeTouched && !isDoorCode(nowDoorCode, doorCodeOn, doorCode)))
  }

  /**
   * The draft after the stored card changed elsewhere (a phone saved it) while the setup is open. Whatever was edited here
   * stays, the network with its password as one; the rest follows [card], a secret that couldn't be read before included.
   * A password nobody typed here still follows a phone's newer one for the same network name.
   */
  fun refreshed(card: GuestCardContent): GuestSetupDraft {
    val keepWifi = wifiEdited
    val merged = copy(
        settings = GuestSetupMerge.keepEdits(settings, savedSettings, card.settings, keepWifi),
        savedSettings = card.settings,
        password = if (passwordTouched || (keepWifi && card.settings.ssid != settings.ssid)) password else card.password,
        savedPassword = card.storedPassword,
        doorCodeOn = if (doorCodeTouched) doorCodeOn else card.doorCode.isNotEmpty(),
        doorCode = if (doorCodeTouched) doorCode else card.doorCode,
        savedDoorCode = card.storedDoorCode)
    return if (merged.step in merged.steps) merged else merged.copy(step = GuestSetupStep.NETWORK)
  }

  private fun stored(written: String?, ok: Boolean, before: GuestSecret.Stored): GuestSecret.Stored = when {
    !ok -> GuestSecret.Stored.Unreadable
    written == null -> before
    else -> GuestSecret.Stored.of(written)
  }

  override fun toString() = "GuestSetupDraft(step=$step, ssidSet=${settings.ssid.isNotBlank()})"

  companion object {
    private const val MIN_WPA = 8
    /** The Wi-Fi standard's limit, in bytes: an accented letter takes two, an emoji four. */
    private const val MAX_SSID_BYTES = 32

    fun from(settings: GuestConfig.Settings, password: String, doorCode: String,
        savedPassword: GuestSecret.Stored = GuestSecret.Stored.of(password),
        savedDoorCode: GuestSecret.Stored = GuestSecret.Stored.of(doorCode)) = GuestSetupDraft(
        settings = settings, password = password, doorCodeOn = doorCode.isNotEmpty(), doorCode = doorCode,
        step = GuestSetupStep.NETWORK, savedPassword = savedPassword, savedDoorCode = savedDoorCode)

    fun from(card: GuestCardContent) =
        from(card.settings, card.password, card.doorCode, card.storedPassword, card.storedDoorCode)
  }
}

/** Field by field, the network's three as one: an edit made here since the save wins, everything else is what is stored. */
internal object GuestSetupMerge {
  fun sameNetwork(a: GuestConfig.Settings, b: GuestConfig.Settings): Boolean =
      a.ssid == b.ssid && a.security == b.security && a.hiddenNetwork == b.hiddenNetwork

  fun keepEdits(mine: GuestConfig.Settings, written: GuestConfig.Settings, stored: GuestConfig.Settings,
      keepNetwork: Boolean = !sameNetwork(mine, written)): GuestConfig.Settings {
    fun <T> pick(of: (GuestConfig.Settings) -> T): T = if (of(mine) == of(written)) of(stored) else of(mine)
    val network = if (keepNetwork) mine else stored
    return stored.copy(
        ssid = network.ssid, security = network.security, hiddenNetwork = network.hiddenNetwork,
        hidePassword = pick { it.hidePassword }, welcome = pick { it.welcome }, checkout = pick { it.checkout },
        goodToKnow = pick { it.goodToKnow }, customNotes = pick { it.customNotes }, contact = pick { it.contact },
        contactName = pick { it.contactName })
  }
}
