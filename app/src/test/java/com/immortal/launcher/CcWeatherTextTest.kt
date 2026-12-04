package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CcWeatherTextTest {
  @Test fun homeAssistantConditionsReadAsWords() {
    assertEquals("Partly cloudy", CcWeatherText.label("partlycloudy"))
    assertEquals("Windy", CcWeatherText.label("windy-variant"))
    assertEquals("Clear", CcWeatherText.label("clear-night"))
    assertEquals("Thunderstorms", CcWeatherText.label("lightning-rainy"))
  }

  @Test fun unknownStatesAreTidiedAndMissingOnesHidden() {
    assertEquals("Light drizzle", CcWeatherText.label("light_drizzle"))
    assertNull(CcWeatherText.label("unavailable"))
    assertNull(CcWeatherText.label(" "))
    assertNull(CcWeatherText.label(null))
  }
}
