/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The on-disk form of Control Center's last-known states ([CcLastKnownJson]), pure. */
class CcLastKnownJsonTest {
  private val now = 2_000_000_000_000L

  private val sample = listOf(
      CcEntity("lock.front", "locked",
          attrs = mapOf("friendly_name" to "Front", "rgb_color" to listOf(255, 0, 0),
              "nested" to mapOf("k" to 1), "missing" to null),
          lastChanged = 1_999_999_000_000L, userId = "u1"),
      CcEntity("light.kitchen", "on", attrs = mapOf("friendly_name" to "Kitchen")))
      .associateBy { it.id }

  @Test fun aRoundTripRestoresEveryFieldIncludingNestedAttributes() {
    val text = CcLastKnownJson.encode(sample, savedAt = now).toString()
    assertEquals(sample, CcLastKnownJson.decode(text, now))
  }

  @Test fun restoredAttributesMatchTheLiveParsersNormalisation() {
    // A persisted entity must be indistinguishable from one the socket parser produced.
    val text = CcLastKnownJson.encode(sample, savedAt = now).toString()
    val lock = CcLastKnownJson.decode(text, now).getValue("lock.front")
    assertEquals(listOf(255, 0, 0), lock.attrs["rgb_color"])
    assertEquals(mapOf("k" to 1), lock.attrs["nested"])
    assertTrue("a null attribute is preserved", lock.attrs.containsKey("missing"))
    assertNull(lock.attrs["missing"])
    assertEquals("u1", lock.userId)
    assertEquals(1_999_999_000_000L, lock.lastChanged)
  }

  @Test fun tokensAndPositionsAreNotWritten() {
    val position = mapOf("latitude" to 51.5, "longitude" to -0.1)
    val saved = listOf(
        CcEntity("camera.door", "idle", mapOf("friendly_name" to "Door", "access_token" to "SECRET",
            "entity_picture" to "/api/camera_proxy/camera.door?token=SECRET")),
        CcEntity("person.sam", "home", position + mapOf("friendly_name" to "Sam", "last" to listOf(position + ("k" to 1)))))
        .associateBy { it.id }
    val text = CcLastKnownJson.encode(saved, savedAt = now).toString()
    for (part in listOf("SECRET", "access_token", "51.5", "latitude", "longitude")) assertTrue(text, part !in text)
    val read = CcLastKnownJson.decode(text, now)
    assertEquals(mapOf("friendly_name" to "Door"), read.getValue("camera.door").attrs)
    assertEquals(mapOf("friendly_name" to "Sam", "last" to listOf(mapOf("k" to 1))), read.getValue("person.sam").attrs)
  }

  @Test fun aStaleCacheIsIgnoredSoDaysOldStatesAreNotPaintedAsCurrent() {
    val text = CcLastKnownJson.encode(sample, savedAt = now).toString()
    assertEquals("just inside the window still restores", sample,
        CcLastKnownJson.decode(text, now + CcLastKnownJson.MAX_AGE_MS))
    assertTrue("past the window restores nothing",
        CcLastKnownJson.decode(text, now + CcLastKnownJson.MAX_AGE_MS + 1).isEmpty())
  }

  @Test fun aPayloadFromAnotherVersionIsIgnored() {
    val text = CcLastKnownJson.encode(sample, savedAt = now)
        .put("v", CcLastKnownJson.VERSION + 1).toString()
    assertTrue(CcLastKnownJson.decode(text, now).isEmpty())
  }

  @Test fun malformedOrEmptyPayloadsNeverThrowAndRestoreNothing() {
    assertTrue(CcLastKnownJson.decode("not json at all", now).isEmpty())
    assertTrue(CcLastKnownJson.decode("", now).isEmpty())
    assertTrue(CcLastKnownJson.decode(JSONObject().toString(), now).isEmpty())
    assertTrue("no entities encode to an empty restore",
        CcLastKnownJson.decode(CcLastKnownJson.encode(emptyMap(), now).toString(), now).isEmpty())
  }

  @Test fun anEntryWithoutAUsableIdIsSkipped() {
    val text = CcLastKnownJson.encode(mapOf("light.kitchen" to CcEntity("light.kitchen", "on")), now)
        .also { it.getJSONArray("entities").getJSONObject(0).put("id", "no-dot") }
        .toString()
    assertTrue(CcLastKnownJson.decode(text, now).isEmpty())
  }
}
