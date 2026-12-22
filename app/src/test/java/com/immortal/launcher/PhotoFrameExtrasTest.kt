/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The real controller with the photo screen's opt-in features on; PhotoFrameGoldenTest pins it with them off. */
class PhotoFrameExtrasTest {
  private fun frame(vararg prefs: Pair<String, Any?>, steps: (PhotoFrameGoldenRig) -> Unit): List<String> {
    val rig = PhotoFrameGoldenRig(mapOf("mode" to ScreensaverConfig.MODE_SMART, "interval_sec" to 17, *prefs))
    return try {
      rig.create(); rig.buildQuietly(); rig.start(); rig.deliver(); rig.advance(0); rig.deliver()
      rig.out.clear()
      steps(rig)
      rig.out.filterNot { it.startsWith(">") }
    } finally { rig.close() }
  }

  private val down = MotionEvent.ACTION_DOWN
  private val move = MotionEvent.ACTION_MOVE
  private val up = MotionEvent.ACTION_UP

  @Test fun aTapExitsExactlyAsWithoutSwipePhotos() {
    val tap = { r: PhotoFrameGoldenRig -> r.touch(down, 300f, 300f); r.touch(up, 310f, 320f, 90) }
    val off = frame(steps = tap)
    assertEquals(off, frame("swipe_photos" to true, steps = tap))
    assertTrue(off.contains("exit"))
  }

  @Test fun aSwipeChangesThePhotoAndABrushDoesNot() {
    fun loads(dx: Float, ms: Long) = frame("swipe_photos" to true) { r ->
      r.touch(down, 900f, 300f); r.touch(up, 900f + dx, 300f, ms)
    }
    assertTrue(loads(-700f, 400).any { "load(" in it })
    listOf(loads(-700f, 40), loads(-140f, 100)).forEach { brush ->
      assertTrue(brush.none { "load(" in it || it == "exit" })
    }
    assertFalse(loads(-700f, 400).contains("exit"))
  }

  @Test fun thePhotoDateReadsAFolderPhotoOnTheWorker() {
    val rig = PhotoFrameGoldenRig(mapOf("mode" to ScreensaverConfig.MODE_SMART, "interval_sec" to 17, "photo_date" to true))
    try {
      rig.reconfigure(mapOf("source" to ScreensaverConfig.SOURCE_FOLDER, "folder_path" to rig.folder("a.jpg", "b.jpg")))
      rig.create(); rig.buildQuietly(); rig.start(); rig.deliver()
      rig.drain("io"); rig.advance(0); rig.deliver()
      assertFalse("nothing is read on the main thread", rig.out.any { "setPhotoDate" in it })
      rig.workers.keys.filter { it != "io" && it != "meta" }.forEach(rig::drain); rig.advance(0)
      assertTrue(rig.out.joinToString("\n"), rig.out.any { "setPhotoDate(null, " in it })
    } finally { rig.close() }
  }
}
