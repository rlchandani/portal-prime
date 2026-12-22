/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.SharedPreferences
import java.io.ByteArrayInputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** At every step, and across a restart at every step, the operator holds a token that works. */
class FleetTokenRotationTest {
  private val old = "synthetic-old"
  private val stored = ScreensaverTestPrefs(mapOf("token" to old, FleetTokenRotation.ROTATION_DUE to true))
  private var clock = 1_000_000L
  private var commits = true

  /** Commits can be made to fail the way Android does: memory changes, the call reports false. */
  private val prefs = object : SharedPreferences by stored {
    override fun edit(): SharedPreferences.Editor = wrap(stored.edit())
  }
  private fun wrap(e: SharedPreferences.Editor): SharedPreferences.Editor = object : SharedPreferences.Editor by e {
    override fun putString(key: String?, value: String?) = also { e.putString(key, value) }
    override fun putLong(key: String?, value: Long) = also { e.putLong(key, value) }
    override fun putBoolean(key: String?, value: Boolean) = also { e.putBoolean(key, value) }
    override fun remove(key: String?) = also { e.remove(key) }
    override fun commit(): Boolean { e.commit(); return commits }
  }

  private var portal = start()
  /** A new process over the same storage. */
  private fun start(): FleetRouter {
    val token = { stored.getString("token", null)!! }
    return FleetRouter(token, { FleetHttpServer.Response(404, "{}") },
        mapOf("/info" to { _ -> FleetHttpServer.Response(200, "{}") }),
        FleetTokenRotation({ prefs }, token, wallMs = { clock }, monotonicMs = { clock }))
  }
  private fun restart() { portal = start() }

  private fun call(path: String, token: String?, method: String = "POST") = portal.handle(FleetHttpServer.Request(
      method, path, "", if (token == null) emptyMap() else mapOf("authorization" to "Bearer $token"),
      ByteArrayInputStream(ByteArray(0)), 0))
  private fun body(r: FleetHttpServer.Response) = JSONObject(String(r.jsonBytes!!))
  private fun works(token: String) = call("/info", token, "GET").status == 200
  private fun begin(token: String? = old) = call(FleetTokenRotation.BEGIN_PATH, token)
  private fun confirm(token: String?) = call(FleetTokenRotation.CONFIRM_PATH, token)
  private fun pending() = body(begin()).getString("token")

  @Test fun theOldTokenWorksUntilTheNewOneIsConfirmed() {
    val reply = begin()
    val fresh = body(reply).getString("token")
    assertEquals("no-store", reply.extraHeaders["Cache-Control"])
    assertTrue(Regex("[0-9a-f]{32}").matches(fresh))
    assertTrue(works(old)); assertFalse("pending opens nothing else", works(fresh))
    assertEquals(401, begin(fresh).status)
    assertEquals(200, confirm(fresh).status)
    assertFalse(works(old)); assertTrue(works(fresh))
    assertFalse(stored.getBoolean(FleetTokenRotation.ROTATION_DUE, false))
    assertFalse(stored.contains(FleetTokenRotation.PENDING))
  }

  @Test fun theOldTokenCannotConfirm() {
    val fresh = pending()
    assertEquals(409, confirm(old).status)
    assertTrue(works(old))
    assertEquals(200, confirm(fresh).status)
  }

  @Test fun anUnconfirmedTokenExpiresAndTheOldOneStays() {
    val fresh = pending()
    clock += FleetTokenRotation.PENDING_MS
    assertEquals(401, confirm(fresh).status)
    assertTrue(works(old))
    assertTrue(stored.getBoolean(FleetTokenRotation.ROTATION_DUE, false))
    assertFalse(stored.contains(FleetTokenRotation.PENDING))
    val late = pending()
    clock -= 1
    assertEquals("the clock went backwards", 401, confirm(late).status)
    assertTrue(works(old))
  }

  @Test fun aRestartInEveryStateLeavesAKnownTokenWorking() {
    restart(); assertTrue(works(old))
    val fresh = pending()
    restart(); assertTrue(works(old)); assertFalse(works(fresh))
    assertEquals(200, confirm(fresh).status)
    restart(); assertTrue(works(fresh)); assertFalse(works(old))
    assertEquals("a repeated confirm", 409, confirm(fresh).status)
    assertEquals("no_pending_token", body(confirm(fresh)).getString("error"))
    assertTrue(works(fresh))
  }

  @Test fun aRestartAfterExpiryKeepsTheOldToken() {
    val fresh = pending()
    clock += FleetTokenRotation.PENDING_MS + 1
    restart()
    assertEquals(401, confirm(fresh).status)
    assertTrue(works(old))
  }

  @Test fun aSecondBeginReplacesTheFirstPendingToken() {
    val first = pending(); val second = pending()
    assertNotEquals(first, second)
    assertEquals(401, confirm(first).status)
    assertTrue(works(old))
    assertEquals(200, confirm(second).status)
    assertTrue(works(second))
  }

  @Test fun callsWithoutTheRightCredentialAreRefused() {
    for (bad in listOf(null, "", "wrong")) {
      assertEquals(401, begin(bad).status)
      assertEquals(401, confirm(bad).status)
    }
    assertFalse(stored.contains(FleetTokenRotation.PENDING))
    pending()
    for (bad in listOf(null, "", "wrong")) assertEquals(401, confirm(bad).status)
    assertEquals(401, call(FleetTokenRotation.CONFIRM_PATH, null, "GET").status)
    assertEquals(405, call(FleetTokenRotation.BEGIN_PATH, old, "GET").status)
    assertTrue(works(old))
  }

  @Test fun beginIsRateLimited() {
    repeat(FleetTokenRotation.MAX_BEGINS) { assertEquals(200, begin().status) }
    val refused = begin()
    assertEquals(429, refused.status)
    assertEquals("600", refused.extraHeaders["Retry-After"])
    assertFalse(body(refused).has("token"))
    clock += FleetTokenRotation.BEGIN_WINDOW_MS
    assertEquals(200, begin().status)
  }

  @Test fun aFailedStorageWriteLeavesTheOldTokenInCharge() {
    commits = false
    assertEquals(503, begin().status)
    assertTrue(works(old)); assertFalse(stored.contains(FleetTokenRotation.PENDING))
    commits = true
    val fresh = pending()
    commits = false
    assertEquals(503, confirm(fresh).status)
    assertTrue(works(old)); assertFalse(works(fresh))
    commits = true
    assertEquals("and it can be tried again", 200, confirm(fresh).status)
    assertTrue(works(fresh))
  }
}
