/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.settings

import android.content.Context
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock

/** Every registry write announces its domain, so an open Settings page reloads it. */
class SettingsDomainChangesTest {
  @Test fun aWriteFromAnyCallerAnnouncesItsDomain() = runBlocking {
    var stored = false
    val domain = SettingsDomain<Boolean>(id = "chime", title = "Chime", load = { stored },
        specs = listOf(BoolSpec(key = "on", title = "On", get = { it }, set = { _, v -> stored = v })))
    val next = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
      withTimeout(2_000) { SettingsDomain.changes.first { it == "chime" } }
    }
    domain.applyValues(mock(Context::class.java), JSONObject().put("on", true))
    assertEquals("chime", next.await())
  }
}
