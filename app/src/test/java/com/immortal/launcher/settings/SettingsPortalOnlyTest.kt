package com.immortal.launcher.settings

import android.content.Context
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

/** Some controls may only be changed at the Portal: the phone remote's writes skip them. */
class SettingsPortalOnlyTest {
  private data class S(val dropIns: Boolean = false, val quality: String = "auto")

  private val writes = mutableMapOf<String, Any>()
  private val domain = SettingsDomain(
      id = "t", title = "T", load = { S() },
      specs = listOf(
          BoolSpec<S>("dropInsOn", "Drop-ins", get = { it.dropIns }, set = { _, v -> writes["dropInsOn"] = v },
              scope = SettingScope.DEVICE),
          StringSpec<S>("quality", "Quality", get = { it.quality }, set = { _, v -> writes["quality"] = v },
              scope = SettingScope.HOUSEHOLD),
      ),
      portalOnlyKeys = setOf("dropInsOn"),
  )
  private val context = mock(Context::class.java)

  @Test fun theRemoteCannotTurnOnDropInsButItsOtherChangesApply() {
    val (applied, refused) = domain.applyFromRemote(context, JSONObject().put("dropInsOn", true).put("quality", "high"))
    assertEquals(setOf("dropInsOn"), refused)
    assertTrue("quality" in applied)
    assertEquals(mapOf<String, Any>("quality" to "high"), writes)
  }

  @Test fun atThePortalTheSameKeyApplies() {
    domain.apply(context, JSONObject().put("dropInsOn", true))
    assertEquals(true, writes["dropInsOn"])
  }
}
