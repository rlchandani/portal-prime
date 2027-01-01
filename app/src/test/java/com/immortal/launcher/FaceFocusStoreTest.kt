/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito

class FaceFocusStoreTest {
  @get:Rule val temporary = TemporaryFolder()

  @Test fun `legacy face entry with no faces on reanalysis is not analyzed again by a peer`() {
    val context = Mockito.mock(Context::class.java)
    Mockito.`when`(context.filesDir).thenReturn(temporary.root)
    val url = "file://${temporary.newFile("old-face.jpg").apply { writeBytes(byteArrayOf(1)) }.path}"
    val file = temporary.root.resolve("face_focus.json")
    file.writeText(JSONObject().put(url, "0.2,0.3,0.8").toString())
    val first = FaceFocusStore(context)
    val peer = FaceFocusStore(context)
    try {
      withDetector { first.warmUp(listOf(url)) }
      Mockito.mockStatic(FaceDetection::class.java).use { detection ->
        detection.`when`<FaceDetector> { FaceDetection.getClient(Mockito.any()) }
            .thenThrow(AssertionError("Legacy no-face upgrade was retried"))
        peer.warmUp(listOf(url))
      }
      assertEquals(FaceFocus.Focus(.2f, .3f), peer.focusFor(url))
      assertEquals(.8f, peer.weightFor(url), 0f)
      assertEquals("0.2,0.3,0.8", JSONObject(file.readText()).getString(url))
    } finally { first.close(); peer.close() }
  }

  @Test fun `seven field regions are validated without losing legacy point or weight`() {
    val file = temporary.root.resolve("face_focus.json")
    val json = JSONObject().put("valid", "0.4,0.6,0.8,0.1,0.2,0.7,0.9")
    val invalid = listOf("NaN,0.2,0.7,0.9", "0.1,Infinity,0.7,0.9",
        "-0.1,0.2,0.7,0.9", "0.1,0.2,1.1,0.9", "0.7,0.2,0.1,0.9",
        "0.1,0.9,0.7,0.2", "0.1,0.2,0.1,0.9", "0.1,0.2,0.7,0.2",
        "bad,0.2,0.7,0.9")
    invalid.forEachIndexed { i, bounds -> json.put("bad$i", "0.4,0.6,0.8,$bounds") }
    file.writeText(json.toString())
    val context = Mockito.mock(Context::class.java)
    Mockito.`when`(context.filesDir).thenReturn(temporary.root)
    val store = FaceFocusStore(context)
    try {
      assertEquals(FaceFocus.Focus(.4f, .6f, FaceFocus.Bounds(.1f, .2f, .7f, .9f)),
          store.focusFor("valid"))
      invalid.indices.forEach { i ->
        assertEquals(FaceFocus.Focus(.4f, .6f), store.focusFor("bad$i"))
        assertEquals(.8f, store.weightFor("bad$i"), 0f)
      }
    } finally { store.close() }
  }

  @Test fun `weighted legacy metadata is upgraded once and persisted with detected bounds`() {
    val context = Mockito.mock(Context::class.java)
    Mockito.`when`(context.filesDir).thenReturn(temporary.root)
    val url = "file://${temporary.newFile("face.jpg").apply { writeBytes(byteArrayOf(1)) }.path}"
    val file = temporary.root.resolve("face_focus.json")
    file.writeText(JSONObject().put(url, "0.2,0.3,0.8").toString())
    val store = FaceFocusStore(context)
    val face = Mockito.mock(Face::class.java)
    val rect = Mockito.mock(Rect::class.java).apply {
      left = 32; top = 48; right = 128; bottom = 144
    }
    Mockito.`when`(face.boundingBox).thenReturn(rect)
    try {
      withDetector(listOf(face)) { store.warmUp(listOf(url, url)) }
      val first = JSONObject(file.readText()).getString(url)
      val parts = first.split(",").map { it.toFloat() }
      assertEquals(7, parts.size)
      assertEquals(listOf(.25f, .4f, .1f, .2f, .4f, .6f),
          listOf(parts[0], parts[1]) + parts.drop(3))
      assertEquals(.73f, parts[2], 1e-5f)
      // A complete region skips SDK work entirely on subsequent warm-ups.
      Mockito.mockStatic(FaceDetection::class.java).use { detection ->
        detection.`when`<FaceDetector> { FaceDetection.getClient(Mockito.any()) }
            .thenThrow(AssertionError("Complete region was reanalyzed"))
        store.warmUp(listOf(url))
      }
      assertEquals(first, JSONObject(file.readText()).getString(url))
    } finally { store.close() }
  }

  @Test fun `stores hydrated before either analysis preserve both cache updates`() {
    val context = Mockito.mock(Context::class.java)
    Mockito.`when`(context.filesDir).thenReturn(temporary.root)
    val first = FaceFocusStore(context)
    val second = FaceFocusStore(context)
    val a = "file://${temporary.newFile("a.jpg").apply { writeBytes(byteArrayOf(1)) }.path}"
    val b = "file://${temporary.newFile("b.jpg").apply { writeBytes(byteArrayOf(1)) }.path}"
    // Both stores saw the same old snapshot. A later warm-up must not erase its peer's result.
    assertNull(first.focusFor(a))
    assertNull(second.focusFor(b))
    withDetector {
      first.warmUp(listOf(a))
      second.warmUp(listOf(b))
    }
    val disk = JSONObject(temporary.root.resolve("face_focus.json").readText())
    assertTrue("First successful analysis was overwritten", disk.has(a))
    assertTrue(disk.has(b))
    assertEquals("", disk.getString(a))
    assertEquals("", disk.getString(b))
  }

  @Test fun `a photo with a newer link is read from there and keeps its own entry`() {
    val context = Mockito.mock(Context::class.java)
    Mockito.`when`(context.filesDir).thenReturn(temporary.root)
    val newest = "file://${temporary.newFile("newest.jpg").apply { writeBytes(byteArrayOf(1)) }.path}"
    val name = "unsupported://first-link"
    withDetector { FaceFocusStore(context).warmUp(listOf(name), link = { if (it == name) newest else it }) }
    val disk = JSONObject(temporary.root.resolve("face_focus.json").readText())
    assertTrue(disk.has(name))
    assertFalse(disk.has(newest))
  }

  @Test fun `failed analysis does not rewrite or create a cache snapshot`() {
    val context = Mockito.mock(Context::class.java)
    Mockito.`when`(context.filesDir).thenReturn(temporary.root)
    withDetector { FaceFocusStore(context).warmUp(listOf("unsupported://photo")) }
    assertFalse(temporary.root.resolve("face_focus.json").exists())
  }

  @Test fun `closed store does not start analysis or publish no-face results`() {
    val context = Mockito.mock(Context::class.java)
    Mockito.`when`(context.filesDir).thenReturn(temporary.root)
    val url = "file://${temporary.newFile("photo.jpg").apply { writeBytes(byteArrayOf(1)) }.path}"
    val store = FaceFocusStore(context)
    store.close()
    withDetector { store.warmUp(listOf(url)) }
    assertFalse(temporary.root.resolve("face_focus.json").exists())
  }

  @Test fun `legacy focus and people weight remain readable without analysis`() {
    temporary.root.resolve("face_focus.json").writeText(
        """{"old":"0.25,0.75","weighted":"0.4,0.6,0.8","empty":""}""")
    val context = Mockito.mock(Context::class.java)
    Mockito.`when`(context.filesDir).thenReturn(temporary.root)
    val store = FaceFocusStore(context)
    assertEquals(FaceFocus.Focus(.25f, .75f), store.focusFor("old"))
    assertEquals(0f, store.weightFor("old"), 0f)
    assertEquals(FaceFocus.Focus(.4f, .6f), store.focusFor("weighted"))
    assertEquals(.8f, store.weightFor("weighted"), 0f)
    assertNull(store.focusFor("empty"))
  }

  @Test fun `photos left out after eight failures are analysed once their links work again`() {
    val context = Mockito.mock(Context::class.java)
    Mockito.`when`(context.filesDir).thenReturn(temporary.root)
    val photo = "file://${temporary.newFile("photo.jpg").apply { writeBytes(byteArrayOf(1)) }.path}"
    val album = (1..12).map { "https://album.test/$it" }
    val expired = AtomicInteger()
    val renewed = AtomicInteger()
    val store = FaceFocusStore(context)
    val cache = FaceFocusCache(temporary.root.resolve("face_focus.json"))
    val mocks = ArrayList<AutoCloseable>()
    try {
      onWorker { openDetector(mocks, emptyList()) }
      assertTrue(store.startWarmUp(album) { expired.incrementAndGet(); "unsupported://expired" }.get(10, TimeUnit.SECONDS))
      awaitAccepted { store.startWarmUp(album) { renewed.incrementAndGet(); photo }.get(10, TimeUnit.SECONDS) }
      assertEquals("the first pass gave up", 8, expired.get())
      // The next read of the album: accepted when the second pass has ended, and nothing is left to do.
      awaitAccepted { store.startWarmUp(album) { renewed.incrementAndGet(); photo }.get(10, TimeUnit.SECONDS) }
      assertEquals(emptyList<String>(), album.filter { cache.needsAnalysis(it) })
      assertEquals("each photo once", 12, renewed.get())
    } finally {
      onWorker { mocks.asReversed().forEach { it.close() } }
      store.close()
    }
  }

  @Test fun `a frame with nothing left to analyse does not stop another frame's analysis`() {
    val context = Mockito.mock(Context::class.java)
    Mockito.`when`(context.filesDir).thenReturn(temporary.root)
    temporary.root.resolve("face_focus.json").writeText("""{"a":"","b":""}""")
    val store = FaceFocusStore(context)
    val other = FaceFocusWork()
    val started = CountDownLatch(1)
    val release = CountDownLatch(1)
    try {
      assertNull("hydrates the cache", store.focusFor("a"))
      other.start { started.countDown(); release.await() }
      assertTrue(started.await(10, TimeUnit.SECONDS))
      assertTrue(store.startWarmUp(listOf("a", "b")).get(10, TimeUnit.SECONDS))
      assertFalse(other.request.cancelled)
    } finally { release.countDown(); other.close(); store.close() }
  }

  @Test fun `whether an album is complete is not worked out on the caller's thread`() {
    val context = Mockito.mock(Context::class.java)
    Mockito.`when`(context.filesDir).thenReturn(temporary.root)
    temporary.root.resolve("face_focus.json").writeText("{\"a\":\"\"}")
    val store = FaceFocusStore(context)
    assertNull("hydrates the cache", store.focusFor("a"))
    val cache = FaceFocusCache(temporary.root.resolve("face_focus.json"))
    val lookups = FaceFocusCache::class.java.getDeclaredField("state").apply { isAccessible = true }.get(cache)
    val held = CountDownLatch(1)
    val release = CountDownLatch(1)
    val returned = CountDownLatch(1)
    var answer: java.util.concurrent.Future<Boolean>? = null
    try {
      Thread { synchronized(lookups) { held.countDown(); release.await() } }.apply { isDaemon = true }.start()
      assertTrue(held.await(10, TimeUnit.SECONDS))
      Thread { answer = store.startWarmUp(listOf("a")); returned.countDown() }.apply { isDaemon = true }.start()
      assertTrue("the caller waited for the look-up", returned.await(3, TimeUnit.SECONDS))
      assertFalse(answer!!.isDone)
      release.countDown()
      assertTrue(answer!!.get(10, TimeUnit.SECONDS))
    } finally { release.countDown(); store.close() }
  }

  /** Static mocks only count on the thread that opened them, and warm-ups run on the one shared worker. */
  private fun onWorker(block: () -> Unit) {
    val done = CountDownLatch(1)
    var failure: Throwable? = null
    FaceFocusWork().start {
      try { block() } catch (error: Throwable) { failure = error } finally { done.countDown() }
    }
    assertTrue("the worker is busy", done.await(10, TimeUnit.SECONDS))
    failure?.let { throw it }
  }

  private fun awaitAccepted(start: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
    while (!start()) {
      assertTrue("no new warm-up was accepted", System.nanoTime() < deadline)
      Thread.sleep(5)
    }
  }

  private fun withDetector(faces: List<Face> = emptyList(), block: () -> Unit) {
    val mocks = ArrayList<AutoCloseable>()
    try { openDetector(mocks, faces); block() } finally { mocks.asReversed().forEach { it.close() } }
  }

  /** Mock only Android decoding and the SDK, until [mocks] are closed. Cache and warm-up behavior stay real. */
  private fun openDetector(mocks: MutableList<AutoCloseable>, faces: List<Face>) {
    val bitmap = Mockito.mock(Bitmap::class.java)
    Mockito.`when`(bitmap.width).thenReturn(320)
    Mockito.`when`(bitmap.height).thenReturn(240)
    val detector = Mockito.mock(FaceDetector::class.java)
    @Suppress("UNCHECKED_CAST")
    val task = Mockito.mock(Task::class.java) as Task<List<Face>>
    Mockito.`when`(task.isComplete).thenReturn(true)
    Mockito.`when`(detector.process(Mockito.any(InputImage::class.java))).thenReturn(task)
    mocks += Mockito.mockStatic(Log::class.java)
    mocks += Mockito.mockConstruction(BitmapFactory.Options::class.java)
    val decoding = Mockito.mockStatic(BitmapFactory::class.java).also { mocks += it }
    decoding.`when`<Bitmap> {
      BitmapFactory.decodeByteArray(Mockito.any(ByteArray::class.java), Mockito.anyInt(),
          Mockito.anyInt(), Mockito.any(BitmapFactory.Options::class.java))
    }.thenAnswer { call ->
      val options = call.getArgument<BitmapFactory.Options>(3)
      options.outWidth = 640
      options.outHeight = 480
      if (options.inJustDecodeBounds) null else bitmap
    }
    val images = Mockito.mockStatic(InputImage::class.java).also { mocks += it }
    images.`when`<InputImage> { InputImage.fromBitmap(bitmap, 0) }
        .thenReturn(Mockito.mock(InputImage::class.java))
    val detection = Mockito.mockStatic(FaceDetection::class.java).also { mocks += it }
    detection.`when`<FaceDetector> { FaceDetection.getClient(Mockito.any()) }.thenReturn(detector)
    val tasks = Mockito.mockStatic(Tasks::class.java).also { mocks += it }
    tasks.`when`<List<Face>> {
      Tasks.await(Mockito.eq(task), Mockito.anyLong(), Mockito.any())
    }.thenReturn(faces)
  }
}
