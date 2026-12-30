/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** When an alert counts as over, and the file that keeps the list. */
class CcAlertHistoryTest {
  @get:Rule val folder = TemporaryFolder()

  private val now = 1_804_270_320_000L
  private val minute = 60_000L
  private val history = CcAlertHistory()

  private fun door(state: String, since: Long, id: String = "binary_sensor.door", battery: Int = 80) =
      CcEntity(id, state, mapOf("device_class" to "door", "friendly_name" to "Back door", "battery_level" to battery), since)

  /** One look at the house: what is active now, five minutes being the time a door may stay open. */
  private fun look(at: Long, vararg entities: CcEntity) {
    val house = entities.associateBy { it.id }
    val active = CcAlerts.active(house, at, warnAfterMin = 5)
    history.observe(CcAlertRules.cards(active, house, { null }, true, at, { "t" }).active, at, emptyMap()) { house[it] }
  }

  private fun rows() = history.resolved.value.map { it.alert.kind to it.alert.since }

  @Test fun aSensorThatIsNotWatchedNowSaysNothing() {
    look(now, door("on", now - 10 * minute))
    look(now + minute)
    look(now + 2 * minute, door("unknown", now + 2 * minute))
    assertEquals(emptyList<Any>(), rows())
    look(now + 3 * minute, door("off", now + minute))
    assertEquals(listOf(CcKind.DOOR to now - 10 * minute), rows())
  }

  /** The door was open all the time, but its five minutes start again. */
  @Test fun aRestartOfHomeAssistantDoesNotCloseTheDoor() {
    look(now, door("on", now - 10 * minute))
    look(now + minute, door("on", now + minute))
    assertEquals(emptyList<Any>(), rows())
    look(now + 7 * minute, door("on", now + minute))
    assertEquals(emptyList<Any>(), rows())
    look(now + 8 * minute, door("off", now + 8 * minute))
    assertEquals("one row, not two", listOf(CcKind.DOOR to now + minute), rows())
  }

  @Test fun closedBeforeTheFiveMinutesWereOverAgain() {
    look(now, door("on", now - 10 * minute))
    look(now + minute, door("on", now + minute))
    look(now + 2 * minute, door("off", now + 2 * minute))
    assertEquals(listOf(CcKind.DOOR to now - 10 * minute), rows())
  }

  @Test fun twoSensorsOfOneDoorMakeOneRow() {
    val other = "cover.door"
    fun cover(state: String, since: Long) = CcEntity(other, state, mapOf("device_class" to "garage", "friendly_name" to "x"), since)
    val sensor = CcEntity("binary_sensor.garage", "on", mapOf("device_class" to "garage_door", "friendly_name" to "y"), now - 9 * minute)
    look(now, sensor, cover("open", now - 9 * minute + 1))
    look(now + 1, sensor, cover("closed", now + 1))
    assertEquals(emptyList<Any>(), rows())
    look(now + 2, sensor.copy(state = "off", lastChanged = now + 2), cover("closed", now + 1))
    assertEquals(1, rows().size)
  }

  @Test fun anOpenDoorDoesNotChargeItsBattery() {
    look(now, door("off", now - minute, battery = 9))
    look(now + 10 * minute, door("on", now, battery = 9))
    assertEquals(emptyList<Any>(), rows())
    look(now + 20 * minute, door("off", now + 20 * minute, battery = 100))
    assertEquals(setOf(CcKind.BATTERY, CcKind.DOOR), rows().map { it.first }.toSet())
  }

  /** The same id each time: the row must not keep the date of the first time. */
  @Test fun aBatteryThatIsLowAgainMovesUp() {
    val month = 30L * 24 * 60 * minute
    look(now, door("off", now, battery = 9)); look(now + 1, door("off", now, battery = 100))
    look(now + 5, door("on", now - 10 * minute)); look(now + 6, door("off", now + 6))
    look(now + month, door("off", now + month, battery = 9)); look(now + month + 1, door("off", now + month, battery = 100))
    assertEquals(listOf(CcKind.BATTERY to now + month, CcKind.DOOR to now - 10 * minute), rows())
  }

  @Test fun theListKeepsTheLastThirty() {
    history.restore((1..CcAlertRules.RESOLVED_MAX).map { row("old$it", it.toLong()) })
    look(now, door("on", now - 10 * minute)); look(now + 1, door("off", now + 1))
    val ids = history.resolved.value.map { it.alert.id }
    assertEquals(CcAlertRules.RESOLVED_MAX, ids.size)
    assertEquals(listOf("binary_sensor.door@${now - 10 * minute}", "old1"), ids.take(2))
  }

  @Test fun kidsModeAlsoHidesWhatWasBefore() {
    val rows = listOf(row("garage", 1, CcKind.GARAGE), row("door", 2), row("leak", 3, CcKind.LEAK, CcSeverity.CRITICAL))
    val kids = ControlCenterConfig.Settings(kids = true, kidsHideGarage = true)
    assertEquals(listOf("door", "leak"), CcAlertRules.allowed(rows, kids).map { it.alert.id })
    assertEquals(rows, CcAlertRules.allowed(rows, kids.copy(kids = false)))
  }

  @Test fun theFileGivesBackTheSameRows() {
    val rows = listOf(row("a", 5, icon = "door"), row("b", 4, CcKind.LEAK, CcSeverity.CRITICAL).let { it.copy(alert = it.alert.copy(deviceClass = "moisture")) })
    val context = mock(Context::class.java)
    `when`(context.noBackupFilesDir).thenReturn(folder.root)
    assertEquals("no file yet", emptyList<CcResolvedAlert>(), CcAlertHistoryStore.load(context))
    CcAlertHistoryStore.save(context, rows)
    assertEquals(rows, CcAlertHistoryStore.load(context))
    assertEquals("nothing half-written is left", 1, folder.root.list()!!.size)
  }

  @Test fun aDamagedFileIsAnEmptyListAndADamagedRowIsLeftOut() {
    val whole = CcAlertHistoryJson.encode(listOf(row("a", 1), row("b", 2)))
    for (text in listOf("", "[]", "{}", whole.dropLast(9), whole.replace("\"v\":1", "\"v\":2")))
      assertEquals(text, emptyList<CcResolvedAlert>(), CcAlertHistoryJson.decode(text))
    val odd = whole.replaceFirst("\"kind\":\"DOOR\"", "\"kind\":\"SOMETHING_NEW\"")
    assertFalse(odd == whole)
    assertEquals(listOf("b"), CcAlertHistoryJson.decode(odd).map { it.alert.id })
  }

  private fun row(id: String, at: Long, kind: CcKind = CcKind.DOOR, severity: CcSeverity = CcSeverity.WARNING, icon: String? = null) =
      CcResolvedAlert(CcAlert(id, severity, kind, "binary_sensor.$id", "Title $id", "Open 5 min", 7L, CcAlertAction.REMIND), at, icon)
}
