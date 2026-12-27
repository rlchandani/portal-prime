/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.HouseholdKeyVaultTest.FakePlain
import com.immortal.launcher.youtube.YtKeystoreSecureStore
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The household key is asked for with every bus packet: a Keystore in trouble must not slow each of them down. */
class HouseholdKeyVaultKeystoreTest {
  @get:Rule val folder = TemporaryFolder()
  private val source = FakeKeySource()
  private val plain = FakePlain()
  private val key = ByteArray(32) { (it * 7 + 1).toByte() }
  private val keys = source.sealingKeys(now = { 0L }) // the clock stands still

  /** As after a restart: nothing opened yet. */
  private fun vault(mayWait: () -> Boolean = { true }) = HouseholdKeyVault(plain,
      YtKeystoreSecureStore(File(folder.root, "key.bin"), "fixture", keys = keys), {}, retirePlaintext = false, mayWait = mayWait)

  @Before fun provisioned() {
    vault().set(key)
    source.created.clear()
  }

  private fun packets(vault: HouseholdKeyVault) = repeat(20) { assertArrayEquals(key, vault.get()) }

  @Test fun aKeystoreThatIsAwayIsWaitedForOnce() {
    source.unreachable = true
    packets(vault())
    assertEquals(3, source.pauses)
    assertEquals(1, source.probes.get())
  }

  @Test fun aDamagedKeyIsNeverWaitedFor() {
    source.failing = true
    packets(vault())
    assertEquals(0, source.pauses)
    assertEquals(emptyList<String>(), source.created.toList())
  }

  @Test fun aLostKeyIsWaitedForOnceAndReplaced() {
    source.keys.clear()
    packets(vault())
    assertEquals(3, source.pauses)
    assertEquals(1, source.probes.get())
    assertEquals(listOf("fixture"), source.created.toList())
  }

  @Test fun theMainThreadGetsTheKeyWithoutTheKeystore() {
    source.unreachable = true
    packets(vault(mayWait = { false }))
    assertEquals(0, source.pauses)
    assertEquals(0, source.probes.get())
  }
}
