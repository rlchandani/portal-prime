package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Customize › Settings opens each widget's own Settings page, never the Settings root. */
class HomeWidgetSettingsPageTest {
  @Test fun kindsWithoutALegacyIdOpenTheirClosestPage() {
    assertEquals(SettingsPageIds.PHONE, HomeWidgetSettingsPage.of(HomeWidgetStore.KIND_ROUTINES).page)
    assertEquals(SettingsPageIds.PHONE, HomeWidgetSettingsPage.of(HomeWidgetStore.KIND_CHORES).page)
    assertEquals(SettingsPageIds.GUEST, HomeWidgetSettingsPage.of(HomeWidgetStore.KIND_WIFI).page)
    assertEquals(SettingsPageIds.JARVIS, HomeWidgetSettingsPage.of(HomeWidgetStore.KIND_SPORTS).page)
    assertEquals("jarvis.learnFromConversations", HomeWidgetSettingsPage.of(HomeWidgetStore.KIND_SPORTS).control)
    assertEquals(SettingsPageIds.JARVIS, settingsControlHome("jarvis.learnFromConversations"))
  }

  @Test fun theCountdownCardOpensTheCountdownsPage() {
    val target = HomeWidgetSettingsPage.of(HomeWidgetStore.KIND_COUNTDOWN)
    assertEquals(SettingsDestination.Page(SettingsPageIds.COUNTDOWNS), SettingsLegacyIds.resolve(target.page, control = target.control))
  }

  @Test fun theQuestionCardHasNothingToSetAndOpensTheWidgetsPage() {
    val target = HomeWidgetSettingsPage.of(HomeWidgetStore.KIND_QUESTION)
    assertEquals(SettingsDestination.Page(SettingsPageIds.WIDGETS), SettingsLegacyIds.resolve(target.page, control = target.control))
  }

  @Test fun existingMappingsAreUnchanged() {
    assertEquals("world", HomeWidgetSettingsPage.of(HomeWidgetStore.KIND_WORLD_CLOCK).page)
    assertEquals("calendar", HomeWidgetSettingsPage.of(HomeWidgetStore.KIND_TODAY).page)
    assertEquals("sources", HomeWidgetSettingsPage.of(HomeWidgetStore.KIND_PHOTO_MEMORY).page)
    assertEquals("quickbar", HomeWidgetSettingsPage.of(HomeWidgetStore.KIND_QUICK_CONTROLS).page)
    assertEquals("crypto", HomeWidgetSettingsPage.of(HomeWidgetStore.KIND_CRYPTO).page)
  }

  @Test fun everyPickableBuiltInKindResolvesToARealDestination() {
    val kinds = (HomeWidgetPicker.everyday + HomeWidgetPicker.more(advanced = true, photoMemoryAllowed = true, sports = true))
        .filter { it != HomeWidgetStore.KIND_TIMERS }
    for (kind in kinds) {
      val target = HomeWidgetSettingsPage.of(kind)
      assertTrue("$kind -> ${target.page} must not fall back to the Settings root",
          SettingsLegacyIds.resolve(target.page, control = target.control) != null)
    }
  }
}
