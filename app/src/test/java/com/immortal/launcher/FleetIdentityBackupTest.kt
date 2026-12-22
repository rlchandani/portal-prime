/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A damaged preferences file must not silently change the fleet token or switch the agent off. */
class FleetIdentityBackupTest {
  @get:Rule val tmp = TemporaryFolder()
  private val file by lazy { File(tmp.root, "fleet-identity.json") }
  private val identity = FleetIdentity(token = "a".repeat(32), enabled = true)

  @Test fun `what was saved comes back`() {
    val backup = FleetIdentityBackup(file)
    assertTrue(backup.save(identity))
    assertEquals(identity, FleetIdentityBackup(file).load())
    assertFalse("no temporary copy of the token stays behind", File(file.path + ".tmp").exists())
  }

  @Test fun `nothing, damaged or incomplete copies are not used`() {
    assertNull(FleetIdentityBackup(file).load())
    for (bad in listOf("", "{", "{}", """{"token":"","enabled":true}""", """{"enabled":true}""", """{"token":"abc"}""")) {
      file.writeText(bad); assertNull(bad, FleetIdentityBackup(file).load())
    }
  }

  @Test fun `an unchanged identity is not written again`() {
    val backup = FleetIdentityBackup(file); backup.save(identity)
    assertTrue(file.setLastModified(1_000_000L))
    assertTrue(backup.save(identity.copy()))
    assertEquals(1_000_000L, file.lastModified())
    assertTrue(backup.save(identity.copy(token = "b".repeat(32))))
    assertEquals("b".repeat(32), backup.load()?.token)
  }

  @Test fun `a copy that was just read is not rewritten at every start`() {
    FleetIdentityBackup(file).save(identity)
    assertTrue(file.setLastModified(1_000_000L))
    val next = FleetIdentityBackup(file); next.load()
    assertTrue(next.save(identity))
    assertEquals(1_000_000L, file.lastModified())
  }

  @Test fun `without a private folder nothing is written or restored`() {
    assertTrue(FleetIdentityBackup(null).save(identity))
    assertNull(FleetIdentityBackup(null).load())
    assertFalse(File("fleet-identity.json").exists())
  }

  @Test fun `only lost preferences are restored, never a token that is still there`() {
    assertEquals(identity, FleetIdentityBackup.toRestore(storedToken = null, saved = identity))
    assertEquals(identity, FleetIdentityBackup.toRestore(storedToken = " ", saved = identity))
    assertNull(FleetIdentityBackup.toRestore(storedToken = "current", saved = identity))
    assertNull("a new Portal has no copy", FleetIdentityBackup.toRestore(storedToken = null, saved = null))
  }

  @Test fun `a failed write is reported and leaves the old copy usable`() {
    val backup = FleetIdentityBackup(file); backup.save(identity)
    val blocked = File(file.path + ".tmp"); assertTrue(blocked.mkdir()); File(blocked, "x").writeText("x")
    assertFalse(backup.save(identity.copy(enabled = false)))
    assertEquals(identity, FleetIdentityBackup(file).load())
  }
}
