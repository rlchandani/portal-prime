/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.`when`

/** The kit's shell-readable agent.json lives only briefly, and never at the cost of the token. */
class FleetManifestTest {
  @get:Rule val temp = TemporaryFolder()
  private val token = "synthetic-fixture"
  private val now = 1_800_000_000_000L
  private lateinit var external: File
  private lateinit var data: File
  private val manifest get() = File(external, "fleet/agent.json")

  @Before fun setUp() {
    external = temp.newFolder("external")
    data = temp.newFolder("data")
    File(external, "fleet").mkdirs()
    File(data, "shared_prefs").mkdirs()
  }

  private fun prefs(vararg values: Pair<String, Any?>) = ScreensaverTestPrefs(mapOf(*values)).also {
    `when`(it.context.getSharedPreferences("fleet_agent", 0)).thenReturn(it)
    `when`(it.context.getExternalFilesDir(null)).thenReturn(external)
    `when`(it.context.dataDir).thenReturn(data)
  }
  private fun onDisk(value: String) = File(data, "shared_prefs/fleet_agent.xml")
      .writeText("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n    <string name=\"token\">$value</string>\n</map>\n")
  private fun oldCopy(value: String = token) {
    manifest.writeText(JSONObject().put("name", "Den").put("token", value).put("enabled", true).toString())
    manifest.setLastModified(now - 86_400_000)
  }

  @Test fun anUpdateRemovesTheOldCopyAndKeepsTheSameToken() {
    val p = prefs("token" to token, "enabled" to true)
    onDisk(token); oldCopy()
    assertNull(FleetConfig.retireManifest(p.context, now))
    assertFalse(manifest.exists())
    assertEquals(token, FleetConfig.token(p.context))
    assertTrue(FleetConfig.tokenRotationDue(p.context))
    assertEquals("only the flag is written", 1, p.writeCount)
  }

  @Test fun theCopyStaysUntilTheTokenIsReadBackFromInternalStorage() {
    val p = prefs("token" to token, "enabled" to true)
    oldCopy()
    assertNotEquals(null, FleetConfig.retireManifest(p.context, now))
    assertTrue("no internal file", manifest.exists())
    onDisk("another-value")
    FleetConfig.retireManifest(p.context, now)
    assertTrue("internal file holds a different token", manifest.exists())
    onDisk(token)
    val backup = File(data, "shared_prefs/fleet_agent.xml.bak").apply { writeText("x") }
    FleetConfig.retireManifest(p.context, now)
    assertTrue("a preference write is under way", manifest.exists())
    backup.delete()
    FleetConfig.retireManifest(p.context, now)
    assertFalse(manifest.exists())
  }

  @Test fun aCopyHoldingATokenWeDoNotHaveIsKept() {
    val p = prefs("token" to token)
    onDisk(token); oldCopy("the-only-other-copy")
    FleetConfig.retireManifest(p.context, now)
    assertTrue(manifest.exists())
  }

  @Test fun provisioningStillHandsTheKitTheExistingTokenForItsPollingWindow() {
    val p = prefs("token" to token, "enabled" to true)
    onDisk(token)
    File(external, "fleet/provision.json").writeText("""{"enabled":true,"name":"Kitchen"}""")
    assertTrue(FleetConfig.applyPendingProvisioning(p.context))
    assertFalse(File(external, "fleet/provision.json").exists())
    val published = manifest.readText()
    // Exactly what provision.sh and provision.ps1 match on.
    assertTrue(published.contains("\"enabled\":true"))
    assertTrue(published.contains("\"token\":\"$token\""))
    assertEquals("Kitchen", JSONObject(published).getString("name"))
    val at = manifest.lastModified()
    assertEquals(FleetManifest.WINDOW_MS - 15_000, FleetConfig.retireManifest(p.context, at + 15_000))
    assertTrue(manifest.exists())
    assertNull(FleetConfig.retireManifest(p.context, at + FleetManifest.WINDOW_MS))
    assertFalse(manifest.exists())
  }

  @Test fun aFreshPortalMintsOneTokenAndPublishesItForTheKit() {
    val p = prefs()
    File(external, "fleet/provision.json").writeText("""{"enabled":true}""")
    assertTrue(FleetConfig.applyPendingProvisioning(p.context))
    val minted = JSONObject(manifest.readText()).getString("token")
    assertTrue(Regex("[0-9a-f]{32}").matches(minted))
    assertEquals(minted, FleetConfig.token(p.context))
  }

  @Test fun ordinaryChangesDoNotWriteTheTokenOutside() {
    val p = prefs("token" to token)
    FleetConfig.setName(p.context, "Study")
    FleetConfig.setEnabled(p.context, true)
    assertFalse(manifest.exists())
    assertFalse(FleetConfig.tokenRotationDue(p.context))
  }

  @Test fun aRotationDropsTheOldTokensExternalCopyAndClearsTheFlag() {
    val p = prefs("token" to token, "enabled" to true)
    onDisk(token); oldCopy()
    val rotation = FleetConfig.tokenRotation(p.context)
    val fresh = JSONObject(String(rotation.begin().jsonBytes!!)).getString("token")
    assertFalse(manifest.readText().contains(fresh))
    assertEquals(200, rotation.confirm("Bearer $fresh").status)
    assertFalse(manifest.exists())
    assertEquals(fresh, FleetConfig.token(p.context))
    assertFalse(FleetConfig.tokenRotationDue(p.context))
  }

  @Test fun aClockThatWentBackwardsDoesNotExtendTheWindow() {
    val p = prefs("token" to token)
    onDisk(token); oldCopy()
    manifest.setLastModified(now + 86_400_000)
    assertNull(FleetConfig.retireManifest(p.context, now))
    assertFalse(manifest.exists())
  }

  @Test fun aSetupFileThatCannotBeReadIsKeptUntilItCan() {
    val file = File(external, "fleet/provision.json")
    val p = prefs("name" to "Den")
    for (raw in listOf("", "{\"enabled\":tr", "{\"name\":\"Kitchen\",\"enabled\":\"perhaps\"}")) {
      file.writeText(raw)
      assertFalse(raw, FleetConfig.applyPendingProvisioning(p.context))
      assertEquals(raw, file.readText())
      assertEquals("Nothing of it is applied", "Den", FleetConfig.name(p.context))
      assertFalse(FleetConfig.isEnabled(p.context))
    }
    file.writeText("{\"name\":\"Kitchen\",\"enabled\":true}")
    assertTrue(FleetConfig.applyPendingProvisioning(p.context))
    assertFalse(file.exists())
    assertEquals("Kitchen", FleetConfig.name(p.context))
    assertTrue(FleetConfig.isEnabled(p.context))
  }
}
