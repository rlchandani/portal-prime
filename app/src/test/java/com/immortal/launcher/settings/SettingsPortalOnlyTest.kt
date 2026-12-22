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

  private var mic = false
  private val micDomain = SettingsDomain(
      id = "m", title = "M", load = { mic },
      specs = listOf(BoolSpec<Boolean>("listen", "Listen", get = { it }, set = { _, v -> mic = v }, scope = SettingScope.DEVICE)),
      portalOnlyToTurnOn = setOf("listen"),
  )

  @Test fun theRemoteCannotTurnOnAMicrophoneSwitchHoweverItSpellsOn() {
    for (on in listOf<Any>(true, "true", " TRUE ", 1, "yes")) {
      assertEquals(emptySet<String>() to setOf("listen"), micDomain.applyFromRemote(context, JSONObject().put("listen", on)))
      assertEquals("asked with $on", false, mic)
    }
  }

  @Test fun theRemoteMayTurnItOffAndMaySendBackAnOnThatIsAlreadyOn() {
    micDomain.apply(context, JSONObject().put("listen", true))
    assertEquals(setOf("listen") to emptySet<String>(), micDomain.applyFromRemote(context, JSONObject().put("listen", true)))
    assertEquals(setOf("listen") to emptySet<String>(), micDomain.applyFromRemote(context, JSONObject().put("listen", false)))
    assertEquals(false, mic)
  }

  @Test fun aPhonesSnapshotOrSceneFollowsTheSameRules() {
    val refused = com.immortal.launcher.RemoteSnapshotPolicy.applyVerified(context, micDomain, JSONObject().put("listen", true))
    assertEquals(false, refused.getBoolean("ok"))
    assertEquals("readback_mismatch", refused.getString("error"))
    assertEquals(false, mic)
    mic = true
    assertTrue(com.immortal.launcher.RemoteSnapshotPolicy.applyVerified(context, micDomain, JSONObject().put("listen", true)).getBoolean("ok"))
    assertTrue(com.immortal.launcher.RemoteSnapshotPolicy.applyVerified(context, micDomain, JSONObject().put("listen", false)).getBoolean("ok"))
    assertEquals(false, mic)
    // Drop-ins: a scene saved on a phone could turn them on; sending the value they already have is still fine.
    assertEquals(false, com.immortal.launcher.RemoteSnapshotPolicy.applyVerified(context, domain, JSONObject().put("dropInsOn", true)).getBoolean("ok"))
    assertTrue("dropInsOn" !in writes)
    assertTrue(com.immortal.launcher.RemoteSnapshotPolicy.applyVerified(context, domain, JSONObject().put("dropInsOn", false)).getBoolean("ok"))
  }

  @Test fun atThePortalTheSameKeyApplies() {
    domain.apply(context, JSONObject().put("dropInsOn", true))
    assertEquals(true, writes["dropInsOn"])
  }
}
