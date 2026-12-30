/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

/** The lamp comes back as it was left, whatever was saved. */
class LampStoreTest {
  private val portal = PrefsPortal()
  private val prefs get() = portal.prefs(LampStore.PREFS)

  @Test fun theFirstVisitOpensTheDefaultAndWritesNothing() {
    assertEquals(ApprovedLampState(.9f, .6f, false), LampStore.load(portal.context))
    assertEquals(0, prefs.writeCount)
  }

  @Test fun brightnessWarmthAndRedLightComeBackAfterARestart() {
    // Both ends of each slider, a typed percentage and a value between two percentages.
    for (brightness in listOf(5 / 100f, .4237f, .57f, 1f)) for (warmth in listOf(0f, .333f, 1f))
      for (red in listOf(true, false)) {
        val left = ApprovedLampState(brightness, warmth, red)
        LampStore.save(portal.context, left)
        assertEquals(left, LampStore.load(portal.context))
      }
  }

  @Test fun anUnchangedLampIsNotWrittenAgain() {
    LampStore.save(portal.context, ApprovedLampState())
    assertEquals(0, prefs.writeCount)
    val left = ApprovedLampState(.3f, .1f, true)
    LampStore.save(portal.context, left)
    LampStore.save(portal.context, left)
    assertEquals(1, prefs.writeCount)
  }

  @Test fun onlyTheLightIsSavedNeverThatItWasOn() {
    LampStore.save(portal.context, ApprovedLampState(.3f, .1f, true))
    assertEquals(setOf("brightness", "warmth", "red"), prefs.all.keys)
  }

  @Test fun aBadBrightnessGivesItsDefaultAndKeepsTheRest() {
    for (bad in listOf(0f, .049f, -1f, 1.01f, Float.NaN, Float.POSITIVE_INFINITY)) {
      prefs.edit().putFloat("brightness", bad).putFloat("warmth", .2f).putBoolean("red", true).apply()
      assertEquals("saved=$bad", ApprovedLampState(.9f, .2f, true), LampStore.load(portal.context))
    }
  }

  @Test fun aBadWarmthGivesItsDefaultAndKeepsTheRest() {
    for (bad in listOf(-.01f, 1.01f, Float.NaN, Float.NEGATIVE_INFINITY)) {
      prefs.edit().putFloat("brightness", .3f).putFloat("warmth", bad).putBoolean("red", true).apply()
      assertEquals("saved=$bad", ApprovedLampState(.3f, .6f, true), LampStore.load(portal.context))
    }
  }

  @Test fun wrongTypesGiveTheDefault() {
    prefs.edit().putString("brightness", ".3").putInt("warmth", 1).putString("red", "true").apply()
    assertEquals(ApprovedLampState(), LampStore.load(portal.context))
  }
}
