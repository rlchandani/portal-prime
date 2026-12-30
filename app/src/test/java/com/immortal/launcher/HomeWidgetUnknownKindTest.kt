/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import com.immortal.launcher.HomeWidgetStore.HomeWidget
import com.immortal.launcher.HomeWidgetStore.Slot
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/**
 * A Portal that is behind (or was rolled back) can hold a layout with a card from a newer version, as an older one does
 * with the Countdown card. It draws the card's kind as a plain card and must never drop it.
 */
class HomeWidgetUnknownKindTest {
  private val newer = HomeWidget(kind = "card_from_a_newer_version", customId = "card_from_a_newer_version:a", spanX = 2, spanY = 4,
      explicitSize = true, slot = Slot(0, 1, 0))
  private val weather = HomeWidget(kind = "weather", customId = "weather:a", slot = Slot(0, 0, 0))
  private val prefs = ScreensaverTestPrefs()
  private val context: Context = prefs.context.also {
    Mockito.`when`(it.getSharedPreferences("immortal_home_widgets", Context.MODE_PRIVATE)).thenReturn(prefs)
    Mockito.`when`(it.getSharedPreferences("immortal_layout", Context.MODE_PRIVATE)).thenReturn(prefs)
  }

  private fun kept() = HomeWidgetStore.load(context).singleOrNull { it.key == newer.key }

  @Test fun theKindIsReallyUnknownHere() {
    assertFalse(newer.kind in RemoteLayoutPolicy.kinds)
    assertEquals("Widget", HomeWidgetPicker.label(newer.kind))
  }

  @Test fun itKeepsItsPlaceAndSizeThroughEveryEditAroundIt() {
    HomeWidgetStore.save(context, listOf(weather, newer))
    assertEquals(newer, kept())
    HomeWidgetStore.add(context, HomeWidget(kind = "alarm", customId = "alarm:a", slot = Slot(0, 3, 0)))
    assertEquals(newer, kept())
    val shown = HomeWidgetStore.load(context)
    val moved = HomeSlots.moveForEditing(shown, weather.key, Slot(1, 0, 0))
    assertNotNull(moved)
    assertTrue(HomeWidgetStore.replaceIfUnchanged(context, shown, moved!!))
    assertEquals(newer, kept())
    HomeWidgetStore.save(context, HomeWidgetStore.without(HomeWidgetStore.load(context), weather.key))
    HomeWidgetStore.dropHomeAssistantWidgetOnce(context)
    HomeWidgetStore.migrateDashboardCards(context)
    assertEquals(newer, kept())
  }

  @Test fun itIsShownAndCanBeMovedInBothLayouts() {
    val placed = HomePresentation.page(listOf(weather, newer), 0)
    assertTrue(newer in HomePresentation.pageWidgets(listOf(weather, newer), placed))
    val unplaced = listOf(weather.copy(slot = null), newer.copy(slot = null))
    assertEquals(unplaced, HomePresentation.pageWidgets(unplaced, HomePresentation.page(unplaced, 0)))
    val moved = HomeSlots.moveForEditing(listOf(weather, newer), newer.key, Slot(0, 2, 0))
    assertEquals(Slot(0, 2, 0), moved?.single { it.key == newer.key }?.slot)
  }

  /** From the phone the whole layout is refused, so it is never saved without the card. */
  @Test fun aPhonesLayoutWithItIsRefusedWholeNotTrimmed() {
    val layout = RemoteLayoutStore.read(context).put("widgets", JSONArray(HomeWidgetStore.serialize(listOf(weather, newer))))
    assertEquals(listOf("invalid_custom_widget", "unknown_widget_kind"), RemoteLayoutPolicy.validate(layout, emptyList()).errors)
    assertEquals(listOf(weather, newer), RemoteLayoutPolicy.widgets(layout))
  }

  @Test fun theCountdownCardIsAcceptedHereAndSurvivesTheRoundTrip() {
    val countdown = HomeWidgetStore.custom(HomeWidgetStore.KIND_COUNTDOWN).copy(slot = Slot(0, 2, 1))
    val layout = RemoteLayoutStore.read(context).put("widgets", JSONArray(HomeWidgetStore.serialize(listOf(countdown))))
    assertTrue(RemoteLayoutPolicy.validate(layout, emptyList()).valid)
    RemoteLayoutStore.apply(context, layout)
    assertEquals(listOf(countdown), HomeWidgetStore.load(context))
  }

  @Test fun noCountdownCardAppearsByItself() {
    HomeWidgetStore.migrateDashboardCards(context)
    assertFalse(HomeWidgetStore.load(context).any { it.kind == HomeWidgetStore.KIND_COUNTDOWN })
  }
}
