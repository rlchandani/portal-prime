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
    assertTrue("the rest of the snapshot goes on", refused.getBoolean("ok"))
    assertEquals("listen", refused.getJSONArray("skipped").getString(0))
    assertEquals(0, refused.getJSONArray("applied").length())
    assertEquals(false, mic)
    mic = true
    assertTrue(com.immortal.launcher.RemoteSnapshotPolicy.applyVerified(context, micDomain, JSONObject().put("listen", true)).getBoolean("ok"))
    assertTrue(com.immortal.launcher.RemoteSnapshotPolicy.applyVerified(context, micDomain, JSONObject().put("listen", false)).getBoolean("ok"))
    assertEquals(false, mic)
    // Drop-ins: a scene saved on a phone could turn them on; sending the value they already have is still fine.
    val mixed = com.immortal.launcher.RemoteSnapshotPolicy.applyVerified(context, domain, JSONObject().put("dropInsOn", true))
    assertTrue(mixed.getBoolean("ok"))
    assertEquals("[\"dropInsOn\"]", mixed.getJSONArray("skipped").toString())
    assertTrue("dropInsOn" !in writes)
    assertTrue(com.immortal.launcher.RemoteSnapshotPolicy.applyVerified(context, domain, JSONObject().put("dropInsOn", false)).getBoolean("ok"))
  }

  @Test fun anOldSnapshotNamingDropInsIsAppliedWithoutThem() {
    val portal = com.immortal.launcher.PrefsPortal()
    val real = CallingSettings.domain
    val calls = SettingsDomain(id = real.id, title = real.title, load = real.load, specs = real.specs,
        portalOnlyKeys = real.portalOnlyKeys)
    com.immortal.launcher.CallingConfig.setDropInsOn(portal.context, true)
    assertTrue(!com.immortal.launcher.RemoteSnapshotPolicy.values(portal.context, listOf(calls)).getJSONObject("calling").has("dropInsOn"))
    val old = JSONObject().put("dropInsOn", false).put("groupsOn", false).put("ringVolume", 30)
    assertTrue(com.immortal.launcher.RemoteSnapshotPolicy.validateValues(calls, old))
    val result = com.immortal.launcher.RemoteSnapshotPolicy.applyVerified(portal.context, calls, old)
    assertTrue(result.toString(), result.getBoolean("ok"))
    assertEquals("[\"dropInsOn\"]", result.getJSONArray("skipped").toString())
    val now = com.immortal.launcher.CallingConfig.load(portal.context)
    assertEquals(Triple(true, false, 30), Triple(now.dropInsOn, now.groupsOn, now.ringVolume))
  }

  @Test fun everySwitchOnlyThePortalMayTurnOnIsLeftOutOfSnapshots() {
    val portalOnly = SettingsDomains.all.flatMap { d ->
      (d.portalOnlyKeys + d.portalOnlyToTurnOn).filter { key -> d.specs.any { it.key == key && it !is StringSpec<*> } }.map { "${d.id}.$it" }
    }.toSet()
    assertEquals(portalOnly, com.immortal.launcher.RemoteSnapshotPolicy.LEFT_OUT)
  }

  @Test fun atThePortalTheSameKeyApplies() {
    domain.apply(context, JSONObject().put("dropInsOn", true))
    assertEquals(true, writes["dropInsOn"])
  }
}
