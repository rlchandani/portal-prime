package com.immortal.launcher.settings

import android.content.Context
import com.immortal.launcher.ScreensaverConfig
import com.immortal.launcher.ScreensaverTestPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject
import org.mockito.Mockito.mock

/**
 * Unit tests for the registry's WRITE path — `apply` (partial writes, alias resolution, coerce/skip,
 * applyWhen guards), the per-batch `onApplied`, and `schemaJson` (sections / defaults / visibleWhen
 * gating). The `Context` is only ever passed through to the setter lambdas, so a Mockito mock that's
 * never dereferenced is enough — no Robolectric needed. Storage itself (the real `*Config` setters)
 * is exercised on-device; here we lock the machinery with recording setters.
 */
class SettingsDomainTest {

  @Test
  fun smbCacheControlIsVisibleOnDeviceAndRemoteWithoutChangingSavedValues() {
    val prefs = ScreensaverTestPrefs(mapOf(
        "source" to ScreensaverConfig.SOURCE_SMB, "smb_host" to "nas",
        "smb_share" to "photos", "cache_enabled" to false, "cache_budget_gb" to 2))
    val before = prefs.all
    val spec = SettingsDomains.screensaver.specs.single { it.key == "cacheEnabled" }
    val snapshot = ScreensaverConfig.load(prefs.context)
    assertTrue(spec.visibleWhen(prefs.context, snapshot))
    val domain = SettingsDomain(
        id = "screensaver", title = "Screensaver",
        load = { ScreensaverConfig.load(prefs.context) }, specs = listOf(spec))
    val controls = domain.schemaJson(prefs.context).getJSONArray("controls")
    assertEquals(1, controls.length())
    assertEquals("cacheEnabled", controls.getJSONObject(0).getString("key"))
    assertFalse(controls.getJSONObject(0).getBoolean("value"))
    assertEquals(before, prefs.all)
    assertEquals(0, prefs.writeCount)
  }

  private val slideshowKeys = setOf("mode", "photo_motion", "keep_people_in_frame", "fit")

  /** The real registered specs and defaults; omit unrelated hardware and app-picker metadata. */
  private fun slideshowDomain(prefs: ScreensaverTestPrefs) =
      SettingsDomain(
          id = "screensaver",
          title = SettingsDomains.screensaver.title,
          load = { ScreensaverConfig.load(prefs.context) },
          specs = SettingsDomains.screensaver.specs.filter { it.key in slideshowKeys },
          defaults = SettingsDomains.screensaver.defaults,
      )

  private fun slideshowControls(prefs: ScreensaverTestPrefs): Map<String, JSONObject> {
    val controls = slideshowDomain(prefs).schemaJson(prefs.context).getJSONArray("controls")
    return (0 until controls.length()).associate {
      val control = controls.getJSONObject(it)
      control.getString("key") to control
    }
  }

  @Test
  fun slideshowSchema_exposesValidatedStylesAndDefaultNativeControls() {
    val controls = slideshowControls(ScreensaverTestPrefs())
    assertTrue("the style must be writable from the remote", "mode" in controls)
    val mode = controls.getValue("mode")
    assertEquals("enum", mode.getString("type"))
    assertEquals("smartFrame", mode.getString("value"))
    assertEquals("smartFrame", mode.getString("default"))
    val options = mode.getJSONArray("options")
    val values = (0 until options.length()).map { options.getJSONObject(it).getString("value") }
    assertEquals(listOf("smartFrame", "portraitPair", "wholePhoto"), values.take(3))
    assertEquals(
        setOf("smartFrame", "portraitPair", "wholePhoto", "galleryPrint", "gallerySpread", "splitGlance", "classic", "shuffle", "kenBurns",
            "diptych", "framed", "galleryWall", "push", "memories", "panorama", "polaroid",
            "mosaic", "filmstrip", "cinema", "heroSidebar"),
        values.toSet())
    assertEquals(values.size, values.toSet().size)
    values.forEachIndexed { index, value ->
      assertEquals(if (ScreensaverConfig.isNativeStage(value)) "everyday" else "advanced",
          options.getJSONObject(index).getString("tier"))
    }
    listOf("photo_motion", "keep_people_in_frame").forEach { key ->
      assertTrue("$key must be a registry control", key in controls)
      assertEquals("bool", controls.getValue(key).getString("type"))
      assertTrue(controls.getValue(key).getBoolean("value"))
      assertTrue(controls.getValue(key).getBoolean("default"))
    }
  }

  @Test
  fun slideshowControls_gateIdenticallyForDeviceAndRemote_withoutClearingStoredChoices() {
    val prefs = ScreensaverTestPrefs(mapOf("photo_motion" to false, "keep_people_in_frame" to false))
    val nativeControls = setOf("photo_motion", "keep_people_in_frame")
    val fitStyles = setOf("smartFrame", "portraitPair", "classic")
    val expected = mapOf(
        "smartFrame" to nativeControls,
        "portraitPair" to nativeControls,
        "wholePhoto" to emptySet(),
        "galleryPrint" to emptySet(),
        "gallerySpread" to emptySet(),
        "classic" to emptySet(),
        "shuffle" to setOf("photo_motion"),
        "kenBurns" to setOf("photo_motion"),
        "diptych" to setOf("photo_motion"),
        "framed" to setOf("photo_motion"),
        "push" to setOf("photo_motion"),
        "memories" to setOf("photo_motion"),
        "panorama" to setOf("photo_motion"),
        "mosaic" to setOf("photo_motion"),
        "cinema" to setOf("photo_motion"),
        "heroSidebar" to setOf("photo_motion"),
        "galleryWall" to emptySet(),
        "polaroid" to emptySet(),
        "filmstrip" to emptySet())
    expected.forEach { (mode, visible) ->
      prefs.edit().putString("mode", mode).apply()
      val controls = slideshowControls(prefs)
      assertEquals("remote controls for $mode", visible, controls.keys.intersect(nativeControls))
      val snapshot = ScreensaverConfig.load(prefs.context)
      val deviceVisible = SettingsDomains.screensaver.specs.filter {
        it.key in nativeControls && it.visibleWhen(prefs.context, snapshot)
      }.map { it.key }.toSet()
      assertEquals("device controls for $mode", visible, deviceVisible)
      val values = SettingsDomains.screensaver.flatJson(snapshot)
      assertFalse(values.getBoolean("photo_motion"))
      assertFalse(values.getBoolean("keep_people_in_frame"))
      assertEquals("fit row for $mode", mode in fitStyles, "fit" in controls)
    }
    prefs.edit().putString("mode", "smartFrame").putBoolean("enabled", false).apply()
    assertTrue(slideshowControls(prefs).keys.intersect(nativeControls + "mode").isEmpty())
  }

  @Test
  fun slideshowApply_roundTripsBooleansAndAllStyles_throughTheRegisteredSetters() {
    val prefs = ScreensaverTestPrefs()
    val domain = SettingsDomains.screensaver
    val applied = domain.applyValues(prefs.context,
        JSONObject().put("photo_motion", false).put("keep_people_in_frame", false))
    assertEquals(setOf("photo_motion", "keep_people_in_frame"), applied)
    var values = domain.flatJson(ScreensaverConfig.load(prefs.context))
    assertFalse(values.getBoolean("photo_motion"))
    assertFalse(values.getBoolean("keep_people_in_frame"))
    val modes = listOf("smartFrame", "portraitPair", "wholePhoto", "galleryPrint", "gallerySpread", "splitGlance", "classic", "shuffle", "kenBurns",
        "diptych", "framed", "galleryWall", "push", "memories", "panorama", "polaroid",
        "mosaic", "filmstrip", "cinema", "heroSidebar")
    modes.forEach { mode ->
      assertEquals(setOf("mode"), domain.applyValues(prefs.context, JSONObject().put("mode", mode)))
      values = domain.flatJson(ScreensaverConfig.load(prefs.context))
      assertEquals(mode, values.getString("mode"))
      assertEquals(mode, slideshowControls(prefs).getValue("mode").getString("value"))
    }
    assertEquals(setOf("photo_motion", "keep_people_in_frame"),
        domain.applyValues(prefs.context,
            JSONObject().put("photo_motion", true).put("keep_people_in_frame", true)))
    values = domain.flatJson(ScreensaverConfig.load(prefs.context))
    assertTrue(values.getBoolean("photo_motion"))
    assertTrue(values.getBoolean("keep_people_in_frame"))
  }

  @Test
  fun slideshowApply_rejectsUnknownStylesAndWrongTypes_withoutWritesOrReset() {
    val prefs = ScreensaverTestPrefs(mapOf("mode" to "diptych"))
    val domain = SettingsDomains.screensaver
    assertTrue("style validation must be declared",
        domain.specs.any { it.key == "mode" && it is EnumSpec })
    assertTrue(domain.applyValues(prefs.context,
        JSONObject().put("mode", "unknown").put("photo_motion", 3)
            .put("keep_people_in_frame", "maybe")).isEmpty())
    listOf(17, true, JSONObject.NULL, JSONObject()).forEach {
      assertTrue(domain.applyValues(prefs.context, JSONObject().put("mode", it)).isEmpty())
    }
    assertEquals(0, prefs.writeCount)
    assertEquals("diptych", ScreensaverConfig.load(prefs.context).mode)
  }

  private data class Snap(
      val flag: Boolean = false,
      val n: Int = 0,
      val choice: String = "a",
      val text: String = "",
  )

  private val ctx: Context = mock(Context::class.java)
  private val writes = mutableListOf<Pair<String, Any?>>()
  private val appliedBatches = mutableListOf<Set<String>>()

  private fun domain(specs: List<SettingSpec<Snap>>) =
      SettingsDomain(
          id = "t",
          title = "T",
          load = { Snap() },
          specs = specs,
          onApplied = { _, keys -> appliedBatches.add(keys) },
      )

  @Test
  fun apply_writesPresentKeys_firesOnAppliedOnce() {
    val d =
        domain(
            listOf(
                BoolSpec("flag", "F", get = { it.flag }, set = { _, v -> writes.add("flag" to v) }),
                IntSpec("n", "N", get = { it.n }, set = { _, v -> writes.add("n" to v) }, min = 0, max = 10),
                StringSpec("text", "T", get = { it.text }, set = { _, v -> writes.add("text" to v) }),
            ))
    val applied = d.apply(ctx, JSONObject().put("flag", true).put("n", 5))
    assertEquals(setOf("flag", "n"), applied) // "text" absent → not applied
    assertEquals(listOf<Pair<String, Any?>>("flag" to true, "n" to 5), writes)
    assertEquals(1, appliedBatches.size) // onApplied fired exactly once for the batch
    assertEquals(setOf("flag", "n"), appliedBatches[0])
  }

  @Test
  fun apply_emptyBodyDoesNotFireOnApplied() {
    domain(listOf(BoolSpec("flag", "F", get = { it.flag }, set = { _, _ -> }))).apply(ctx, JSONObject())
    assertTrue(appliedBatches.isEmpty())
  }

  @Test
  fun apply_resolvesAliasToCanonicalKey() {
    val d =
        domain(
            listOf(
                BoolSpec(
                    "widgetOn",
                    "W",
                    get = { it.flag },
                    set = { _, v -> writes.add("widgetOn" to v) },
                    aliases = listOf("enabled"))))
    val applied = d.apply(ctx, JSONObject().put("enabled", false)) // legacy alias
    assertEquals(setOf("widgetOn"), applied) // reported under the canonical key, not the alias
    assertEquals(listOf<Pair<String, Any?>>("widgetOn" to false), writes)
  }

  @Test
  fun enum_skipsValueWhenCoerceReturnsNull() {
    val d =
        domain(
            listOf(
                EnumSpec(
                    "choice",
                    "C",
                    get = { it.choice },
                    set = { _, v -> writes.add("choice" to v) },
                    options = listOf("a" to "A", "b" to "B"),
                    coerce = { if (it == "a" || it == "b") it else null })))
    assertTrue(d.apply(ctx, JSONObject().put("choice", "z")).isEmpty()) // unknown → skipped
    assertTrue(writes.isEmpty())
    assertEquals(setOf("choice"), d.apply(ctx, JSONObject().put("choice", "b"))) // valid → applied
  }

  @Test
  fun int_rejectsNonNumericAndOutOfRange_soAppliedSetIsTruthful() {
    val d =
        domain(
            listOf(IntSpec("n", "N", get = { it.n }, set = { _, v -> writes.add("n" to v) }, min = 0, max = 10)))
    // Wrong type and out-of-range are REJECTED (not coerced to 0 / silently clamped + reported applied).
    assertTrue("non-numeric rejected", d.apply(ctx, JSONObject().put("n", "abc")).isEmpty())
    assertTrue("above max rejected", d.apply(ctx, JSONObject().put("n", 99)).isEmpty())
    assertTrue("below min rejected", d.apply(ctx, JSONObject().put("n", -1)).isEmpty())
    assertTrue("no write happened for any rejected value", writes.isEmpty())
    // In-range applies; a numeric string coerces.
    assertEquals(setOf("n"), d.apply(ctx, JSONObject().put("n", 7)))
    assertEquals(setOf("n"), d.apply(ctx, JSONObject().put("n", "3")))
    assertEquals(listOf<Pair<String, Any?>>("n" to 7, "n" to 3), writes)
  }

  @Test
  fun int_wrapField_acceptsOutOfRange_forTheStepperWrap() {
    val seen = mutableListOf<Int>()
    val d =
        domain(
            listOf(
                IntSpec(
                    "t", "T", get = { it.n }, set = { _, v -> seen.add(v) }, min = 0, max = 1439, wrap = true)))
    // A time-of-day (wrap) field legitimately receives the stepper's -step at 0; range check is skipped
    // and the setter wraps it. (Non-wrap fields would reject this — see the test above.)
    assertEquals(setOf("t"), d.apply(ctx, JSONObject().put("t", -15)))
    assertEquals(listOf(-15), seen)
  }

  @Test
  fun bool_rejectsNonBoolean() {
    val d = domain(listOf(BoolSpec("flag", "F", get = { it.flag }, set = { _, v -> writes.add("flag" to v) })))
    assertTrue(d.apply(ctx, JSONObject().put("flag", "maybe")).isEmpty()) // garbage string → skipped
    assertTrue(d.apply(ctx, JSONObject().put("flag", 3)).isEmpty()) // number → skipped
    assertTrue(writes.isEmpty())
    assertEquals(setOf("flag"), d.apply(ctx, JSONObject().put("flag", true)))
    assertEquals(setOf("flag"), d.apply(ctx, JSONObject().put("flag", "false"))) // "true"/"false" accepted
  }

  @Test
  fun string_applyWhenGuardSkipsBlank() {
    val d =
        domain(
            listOf(
                StringSpec(
                    "text",
                    "T",
                    get = { it.text },
                    set = { _, v -> writes.add("text" to v) },
                    applyWhen = { it.isNotBlank() })))
    assertTrue(d.apply(ctx, JSONObject().put("text", "")).isEmpty()) // blank guarded out
    assertEquals(setOf("text"), d.apply(ctx, JSONObject().put("text", "hi")))
  }

  @Test
  fun secretString_redactsInSchema_andBlankSubmitKeepsValue() {
    var stored = "hunter2"
    val spec = StringSpec<Snap>("pw", "Password", get = { stored }, set = { _, v -> stored = v }, secret = true)
    val meta = spec.metaJson(ctx, Snap())
    assertEquals("", meta.getString("value")) // cleartext never leaves the device
    assertTrue(meta.getBoolean("secret"))
    assertTrue(meta.getBoolean("hasValue")) // but the client knows one is set
    assertFalse(spec.applyFrom(ctx, JSONObject().put("pw", ""))) // blank = leave unchanged
    assertEquals("hunter2", stored)
    assertTrue(spec.applyFrom(ctx, JSONObject().put("pw", "newpass"))) // a real value writes
    assertEquals("newpass", stored)
  }

  @Test
  fun clearSecret_removesAStoredSecret_andNothingElse() {
    val stored = mutableMapOf("pw" to "hunter2", "name" to "me")
    val batches = mutableListOf<Set<String>>()
    val d = SettingsDomain(id = "t", title = "T", load = { Snap() }, onApplied = { _, keys -> batches.add(keys) }, specs = listOf(
        StringSpec<Snap>("pw", "Password", get = { stored.getValue("pw") }, set = { _, v -> stored["pw"] = v }, secret = true),
        StringSpec<Snap>("name", "Name", get = { stored.getValue("name") }, set = { _, v -> stored["name"] = v })))
    assertTrue(d.clearSecret(ctx, "pw"))
    assertFalse("only secrets", d.clearSecret(ctx, "name"))
    assertEquals(mapOf("pw" to "", "name" to "me"), stored)
    assertEquals(listOf(setOf("pw")), batches)
  }

  @Test
  fun schemaJson_tagsSections_injectsDefaults_gatesHidden() {
    val d =
        SettingsDomain(
            id = "t",
            title = "T",
            load = { Snap(flag = true, n = 3) },
            specs =
                listOf(
                    BoolSpec("flag", "F", get = { it.flag }, set = { _, _ -> }),
                    IntSpec("n", "N", get = { it.n }, set = { _, _ -> }, min = 0, max = 10, visible = { _, s -> s.flag }),
                    IntSpec("hid", "H", get = { 1 }, set = { _, _ -> }, min = 0, max = 10, visible = { _, s -> !s.flag }),
                ),
            sections = mapOf("n" to "Group"),
            defaults = { Snap(flag = false, n = 7) },
        )
    val controls = d.schemaJson(ctx).getJSONArray("controls")
    val byKey = (0 until controls.length()).associate { controls.getJSONObject(it).getString("key") to controls.getJSONObject(it) }
    assertEquals(2, controls.length()) // "hid" gated out (flag=true → !flag=false)
    assertFalse(byKey.getValue("flag").has("section")) // ungrouped
    assertEquals("Group", byKey.getValue("n").getString("section"))
    assertEquals(false, byKey.getValue("flag").getBoolean("default")) // from the defaults snapshot
    assertEquals(7, byKey.getValue("n").getInt("default"))
    assertEquals(3, byKey.getValue("n").getInt("value")) // current value, not default
  }

  @Test
  fun screensaverRegistry_coversEveryPersistedField_orExplicitlyAccountsForIt() {
    // Instance fields only — drops Compose's synthetic static `$stable` and any Companion.
    val fields =
        com.immortal.launcher.ScreensaverConfig.Settings::class.java.declaredFields
            .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { it.name }
            .toSet()
    // The new controls use snake_case wire keys while their immutable snapshot fields are camelCase.
    val wireFields = mapOf("photo_motion" to "photoMotion", "keep_people_in_frame" to "keepPeopleInFrame")
    val specKeys = (SettingsDomains.screensaver.specs + SettingsDomains.calendar.specs)
        .map { wireFields[it.key] ?: it.key }.toSet()
    // Fields not bound by a direct value spec, and why: photo-source credentials + the clock-face
    // and dismiss-target pickers are managed by their own Activities (reached via a NavSpec); the
    // calendar fields are owned by the calendar domain under different wire keys (widgetOn/url/
    // range/size/side). New persisted settings must get a spec or be added here — a deliberate gate.
    val managedElsewhere =
        setOf(
            "immichUrl", "immichKey", "immichAlbumId", "immichAlbumName",
            "smbHost", "smbShare", "smbPath", "smbUser", "smbPass",
            "davUrl", "davUser", "davPass", "webUrl",
            "facesEnabled", "faceId", "faceSizeIndex",
            "dismissAppComponent", "dismissHaDashboard",
            "calendarUrl", "calendarEnabled", "calendarRange", "calendarSize", "calendarSide",
        )
    val uncovered = fields - specKeys - managedElsewhere
    assertTrue(
        "ScreensaverConfig.Settings has persisted fields neither in the registry nor accounted for: $uncovered",
        uncovered.isEmpty())
  }

  @Test
  fun immortalRegistry_coversEveryPersistedField_orExplicitlyAccountsForIt() {
    // The on-device Immortal screen now renders its top-level controls from this domain, so a new
    // ImmortalSettings.Settings field that nobody adds a spec for would silently never appear. Every
    // field is currently bound by a value spec (the multi-room ones gate on the master toggle), so
    // managedElsewhere is empty — a new field must get a spec or be listed here, a deliberate gate.
    val fields =
        com.immortal.launcher.ImmortalSettings.Settings::class.java.declaredFields
            .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { it.name }
            .toSet()
    val specKeys = SettingsDomains.immortal.specs.map { it.key }.toSet()
    // "constrainPageWidth" was removed as a DEAD control (no consumer ever read it); the storage
    // field is retained to avoid churn. See settings-reimagining-audit.
    val managedElsewhere = setOf("constrainPageWidth")
    val uncovered = fields - specKeys - managedElsewhere
    assertTrue(
        "ImmortalSettings.Settings has persisted fields neither in the registry nor accounted for: $uncovered",
        uncovered.isEmpty())
  }

  @Test
  fun allDomains_sectionKeysMatchRealSpecs() {
    SettingsRegistry.domains.forEach { dom ->
      val specKeys = dom.specs.map { it.key }.toSet()
      val orphaned = dom.sections.keys - specKeys
      assertTrue("domain '${dom.id}' has section keys with no matching spec: $orphaned", orphaned.isEmpty())
    }
  }

  @Test
  fun chimeRegistry_coversEveryPersistedField_orExplicitlyAccountsForIt() {
    // The on-device Chime screen renders its scalar controls from this domain, so a new
    // ChimeConfig.Settings field that nobody adds a spec for would silently never appear on-device
    // or on the remote. The bespoke installed-voice chooser shares the voice-identity spec's apply
    // boundary even though it owns presentation. Every persisted field must now have a spec.
    val fields =
        com.immortal.launcher.ChimeConfig.Settings::class.java.declaredFields
            .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { it.name }
            .toSet()
    val specKeys = SettingsDomains.chime.specs.map { it.key }.toSet()
    val uncovered = fields - specKeys
    assertTrue(
        "ChimeConfig.Settings has persisted fields neither in the registry nor accounted for: $uncovered",
        uncovered.isEmpty())
  }

  @Test
  fun welcomeRegistry_coversEveryPersistedField_orExplicitlyAccountsForIt() {
    // The registry has no FloatSpec, so opacity + letter spacing stay in the bespoke
    // WelcomeSettingsActivity, as does the S/M/L textScale (a bespoke PickerRow). The ARGB color
    // ints use bespoke color pickers, the greeting texts are free-text editors, and the TTS voice is
    // an on-device voice picker — all managed by the Activity. Duration + 4 toggles are spec'd.
    // (greetingSize/clockSize/dateSize are now computed from textScale, not persisted fields.)
    val fields =
        com.immortal.launcher.WelcomeConfig.Settings::class.java.declaredFields
            .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { it.name }
            .toSet()
    val specKeys = SettingsDomains.welcome.specs.map { it.key }.toSet()
    val managedElsewhere =
        setOf(
            "greetingNight", "greetingMorning", "greetingAfternoon", "greetingEvening",
            "userName", "greetingColor", "clockColor", "dateColor",
            "backgroundOpacity", "textScale", // text sizes consolidated into one S/M/L preset
            "greetingLetterSpacing", "ttsVoice")
    val uncovered = fields - specKeys - managedElsewhere
    assertTrue(
        "WelcomeConfig.Settings has persisted fields neither in the registry nor accounted for: $uncovered",
        uncovered.isEmpty())
  }

  @Test
  fun digitalClockRegistry_coversEveryPersistedField() {
    // The on-device Clock screen renders its controls from this domain. Every persisted field is a
    // scalar bound by a spec. "face" is an ADDITIONAL synthetic spec (a curated preset that reads
    // via faceOf and writes style+font+color+glow via setFace) — it's not a persisted field, so it's
    // excluded from the field/spec equality check.
    val fields =
        com.immortal.launcher.DigitalClockConfig.Settings::class.java.declaredFields
            .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { it.name }
            .toSet()
    val syntheticSpecs = setOf("face")
    val specKeys = SettingsDomains.digitalclock.specs.map { it.key }.toSet() - syntheticSpecs
    assertEquals(fields, specKeys)
  }

  @Test
  fun sunriseRegistry_coversEveryPersistedField_orExplicitlyAccountsForIt() {
    // `days` is a Set<Int> (which days of the week) managed by the bespoke day-picker in
    // SunriseSettingsActivity — the registry models scalars, not sets. The 5 scalar fields
    // are all bound by specs.
    val fields =
        com.immortal.launcher.SunriseConfig.Config::class.java.declaredFields
            .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { it.name }
            .toSet()
    val specKeys = SettingsDomains.sunrise.specs.map { it.key }.toSet()
    val managedElsewhere = setOf("days")
    val uncovered = fields - specKeys - managedElsewhere
    assertTrue(
        "SunriseConfig.Config has persisted fields neither in the registry nor accounted for: $uncovered",
        uncovered.isEmpty())
  }

  @Test
  fun guestsRegistry_coversEveryPersistedField_andNeverThePassword() {
    val fields =
        com.immortal.launcher.GuestConfig.Settings::class.java.declaredFields
            .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { it.name }
            .toSet()
    val domain = GuestSettings.domain
    assertEquals(fields, domain.specs.map { it.key }.toSet())
    assertTrue("guests domain is registered", SettingsDomains.all.contains(domain))
    assertTrue("no password-like key may enter the registry",
        domain.specs.none { it.key.contains("pass", ignoreCase = true) && it.key != "hidePassword" })
  }

  @Test
  fun guestsRegistry_neverHoldsTheDoorCodeOrTheFirstCardsFreeTextLines() {
    val keys = GuestSettings.domain.specs.map { it.key }.toSet()
    assertTrue("the door code is a secret now", "doorCode" !in keys)
    assertTrue(keys.none { it in setOf("houseNote", "emergency") })
  }

  @Test
  fun guestsRegistry_rejectsMultiLineOrOverlongTextAndNonChoices() {
    val welcome = GuestSettings.domain.specs.first { it.key == "welcome" } as StringSpec<*>
    assertTrue(welcome.applyWhen("Hi!"))
    assertTrue(welcome.applyWhen(""))
    assertFalse(welcome.applyWhen("a\nb"))
    assertFalse(welcome.applyWhen("x".repeat(com.immortal.launcher.GuestConfig.MAX_TEXT + 1)))
    val checkout = GuestSettings.domain.specs.first { it.key == "checkout" } as StringSpec<*>
    assertTrue(checkout.applyWhen("11:00"))
    assertTrue(checkout.applyWhen(""))
    assertFalse(checkout.applyWhen("11:00 on Sunday"))
    val notes = GuestSettings.domain.specs.first { it.key == "customNotes" } as StringSpec<*>
    assertTrue(notes.applyWhen("Bins out Tuesday|Spare key under the mat"))
    assertFalse(notes.applyWhen("a||b"))
    val security = GuestSettings.domain.specs.first { it.key == "security" } as EnumSpec<*>
    assertNull(security.coerce("wpa3-enterprise"))
    assertEquals("wep", security.coerce("wep"))
    assertEquals("sae", security.coerce("sae"))
    val contact = GuestSettings.domain.specs.first { it.key == "contact" } as EnumSpec<*>
    assertEquals("text", contact.coerce("text"))
    assertNull(contact.coerce("phone_number"))
  }

  @Test
  fun mqttRegistry_specKeysArePinned() {
    // mqtt still uses Context as the snapshot — no aggregate `Settings` data class for the reflection
    // tripwire to enumerate. Pin the spec-key set: a new MqttConfig setting forces a conscious update
    // here (and a spec) rather than silently shipping with no remote/registry exposure.
    assertEquals(
        setOf("enabled", "host", "port", "username", "password", "useTls", "extraEntities", "validateCert"),
        SettingsDomains.mqtt.specs.map { it.key }.toSet())
  }

  @Test
  fun quickbarRegistry_coversEveryPersistedField() {
    // quickbar now has a real QuickBarConfig.Settings snapshot (so it renders through SettingsRows on
    // both surfaces) — give it the same reflection tripwire as screensaver/immortal.
    val fields =
        com.immortal.launcher.QuickBarConfig.Settings::class.java.declaredFields
            .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { it.name }
            .toSet()
    val specKeys = SettingsDomains.quickbar.specs.map { it.key }.toSet()
    assertEquals(fields, specKeys)
  }

  @Test
  fun immortalEnums_rejectValuesOutsideTheirOptions() {
    // Guards the strict coercers: the Immortal display enums write the raw string straight to prefs
    // (no normalising setter), so without a coercer a remote push of an unrecognised value would
    // persist garbage into a constrained field. Each must accept its options and skip anything else.
    listOf("weatherUnit", "tileSize", "weatherWidget", "clockFormat").forEach { key ->
      val spec = SettingsDomains.immortal.specs.first { it.key == key } as EnumSpec<*>
      spec.options.forEach { (value, _) ->
        assertEquals("enum '$key' must accept its own option '$value'", value, spec.coerce(value))
      }
      assertNull("enum '$key' must skip an unrecognised value", spec.coerce("not-a-real-value"))
    }
  }

  @Test
  fun everyPersistedConfig_isRegisteredAsADomain_orExplicitlyExcepted() {
    // The per-domain tripwires above only fire for Configs that ARE registered — nothing forced a
    // NEW *Config to be wired into the registry at all, which is how CameraConfig/TimerConfig/
    // CountdownConfig/NotesConfig shipped with no on-device UI and no phone-remote exposure. This is
    // the global gate: every *Config in the launcher source is either backed by a SettingsDomain
    // (so the declarative registry renders it on-device AND on the remote for free) or is listed
    // below with a reason. Adding a *Config without doing one of those turns this test red.
    val dir = findLauncherSourceDir()
    val configs =
        (dir.listFiles { f -> f.name.endsWith("Config.kt") } ?: arrayOf())
            .map { it.name.removeSuffix(".kt") }
            .toSet()

    // Scalar user settings that flow through a registered SettingsDomain (on-device + remote).
    val registeredAsDomain =
        setOf(
            "ScreensaverConfig",
            "DinnerConfig",
            "ChimeConfig",
            "DigitalClockConfig",
            "WelcomeConfig",
            "SunriseConfig",
            "QuickBarConfig",
            "HomeDashboardConfig",
            // ShareSettings.domain, added to SettingsDomains.all at integration (Share to Portal).
            "ShareConfig",
            // HouseholdListSettings.domain; added to SettingsDomains.all at integration (shared list).
            "HouseholdListConfig",
            // GuestSettings.domain (Guest card); the Wi-Fi password and door code are GuestSecret stores, not prefs.
            "GuestConfig",
            // MusicSettings.domain (Settings › Music: quieter music during quiet hours).
            "MusicNightConfig",
            // FollowMeSettings.domain ("Music follows you", Settings › Music).
            "FollowMeConfig",
            // AnnounceSettings.domain (Settings › Sounds › Announcements).
            "AnnounceConfig",
            // AlarmSkipSettings.domain (Settings › Alarms & Wake › Skip the next ring).
            "AlarmSkipConfig",
            // NoteOnHomeSettings.domain (Settings › Home Screen › Show the note from Tools on Home).
            "NoteOnHomeConfig",
            // WeatherFullSettings.domain (Settings › Widgets › Weather › Weather in full).
            "WeatherFullConfig",
            // NewsSourceSettings.domain (Settings › Widgets › News › Source and age under headlines).
            "NewsSourceConfig",
            // CalendarWeekSettings.domain (Settings › Widgets › Calendar › The coming week).
            "CalendarWeekConfig",
            // TomorrowCardSettings.domain (Settings › Home Screen › Tomorrow card in the evening).
            "TomorrowCardConfig",
            // ReminderLaterSettings.domain (Settings › Home Screen › Later buttons on a due reminder).
            "ReminderLaterConfig",
            // TimerFavouritesSettings.domain (Settings › Home Screen › Timers you use often).
            "TimerFavouritesConfig",
            // BriefingDueSettings.domain (Settings › Alarms & Wake › Reminders and birthdays in the briefing).
            "BriefingDueConfig",
            // BriefingSettings.domain (Settings › Alarms & Wake › Morning briefing).
            "BriefingConfig",
            // DoorbellSettings.domain (Settings › Home Assistant › Doorbell).
            "DoorbellConfig",
            // ControlCenterSettings.domain (Settings › Home Assistant › Control Center); the kids PIN
            // hash is a Portal-only secret, not a setting.
            "ControlCenterConfig",
            // UpdateSettings.domain (Settings › About & Health › Automatic updates).
            "OtaWaitConfig",
            // CallingSettings.domain (Settings › Calls); privacy rules are locked rows, not settings.
            "CallingConfig",
            // Context-typed domains (no aggregate Settings class); pinned by their own tests above.
            "MqttConfig",
            "FleetConfig",
        )

    // Deliberately NOT scalar domains: collections of user-created entries, or user content, edited
    // in their own Activity. The registry models scalars — a GroupSpec is the planned remote home
    // (see docs/design/feature-integration.md). Each STILL must be reachable from a home tile /
    // NavSpec; that reachability is enforced by the integration work, not by this unit test.
    val exemptCollectionsOrContent =
        mapOf(
            "CameraConfig" to "collection: saved RTSP cameras (CameraViewerActivity)",
            "TimerConfig" to "collection: kitchen timer instances (home chips)",
            "CountdownConfig" to "collection: countdown events (CountdownSettingsActivity)",
            "CountdownSleepsConfig" to "one switch of the Countdown card, off and without a row until its look is decided",
            "StoryPlaceConfig" to "one switch of the Bedtime story, off and without a row until its look is decided",
            "ReminderAnyDayConfig" to "one switch of the reminder sheet, off and without a row until its look is decided",
            "QueueUndoConfig" to "one switch of Music's Up next, off and without a row until its look is decided",
            "NotesConfig" to "user content: sticky / voice note (AudioNote)",
            "AlarmConfig" to "bespoke scalar editor: wake-up alarm (AlarmSettingsActivity, Tools tile)",
            "CryptoConfig" to "collection: tracked coins for the crypto widget (CryptoSettingsActivity)",
            "NewsConfig" to "collection: RSS/Atom feed subscriptions for the news widget (NewsSettingsActivity)",
            "StocksConfig" to "collection: tracked tickers for the stocks widget (StocksSettingsActivity)",
            "AlpacaConfig" to "external-service credentials (Alpaca key/secret), like MqttConfig; edited in Stocks/Options",
            "OptionsScanConfig" to "collection+params: options-scanner config (OptionsSettingsActivity)",
            "HaConfig" to "external-service connection (HA URL/token) + pinned entities (HaSettingsActivity)",
        )

    val classified = registeredAsDomain + exemptCollectionsOrContent.keys
    val unclassified = configs - classified
    assertTrue(
        "Persisted *Config with no registry home and no documented exception: $unclassified. " +
            "Either register a SettingsDomain (renders on-device + on the phone remote), or add it " +
            "to exemptCollectionsOrContent with a reason and wire a tile/NavSpec to reach it.",
        unclassified.isEmpty())
    val stale = classified - configs
    assertTrue(
        "Config-registration tripwire lists names with no matching *Config.kt (renamed/removed?): $stale",
        stale.isEmpty())
  }

  /** Locate `.../com/immortal/launcher` from whatever working dir the test runner uses. */
  private fun findLauncherSourceDir(): java.io.File {
    val rel = "src/main/java/com/immortal/launcher"
    var base: java.io.File? = java.io.File("").absoluteFile
    repeat(6) {
      val b = base ?: return@repeat
      for (cand in listOf(java.io.File(b, rel), java.io.File(b, "app/$rel"))) {
        if (cand.isDirectory) return cand
      }
      base = b.parentFile
    }
    throw IllegalStateException(
        "could not locate $rel from ${java.io.File("").absolutePath}")
  }
}
