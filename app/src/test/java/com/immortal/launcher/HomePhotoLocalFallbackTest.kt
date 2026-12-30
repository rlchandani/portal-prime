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
import android.graphics.Matrix
import android.graphics.Rect
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito

/** Actual Home loader and local enumeration; only Android decoding is substituted. */
class HomePhotoLocalFallbackTest {
  @get:Rule val temporary = TemporaryFolder()

  @Test fun corruptBoundsFirstFallsThroughToValidSecond() {
    withPhotos(listOf("01_bad.jpg" to "bad", "02_good.png" to "good")) { actual, good, attempts, _ ->
      assertSame(good, actual)
      assertEquals(listOf("bad:bounds", "good:bounds", "good:full"), attempts)
    }
  }

  @Test fun nullFullDecodeFirstFallsThroughToValidSecond() {
    withPhotos(listOf("01_bad.jpg" to "full-null", "02_good.png" to "good")) { actual, good, attempts, _ ->
      assertSame(good, actual)
      assertEquals(listOf("full-null:bounds", "full-null:full", "good:bounds", "good:full"), attempts)
    }
  }

  @Test fun throwingDecoderFirstFallsThroughToValidSecond() {
    withPhotos(listOf("01_bad.jpg" to "throws", "02_good.png" to "good")) { actual, good, attempts, _ ->
      assertSame(good, actual)
      assertEquals(listOf("throws:bounds", "good:bounds", "good:full"), attempts)
    }
  }

  @Test fun validFirstStopsBeforeReadingLaterImage() {
    withPhotos(listOf("01_good.png" to "good", "02_bad.jpg" to "throws")) { actual, good, attempts, _ ->
      assertSame(good, actual)
      assertEquals(listOf("good:bounds", "good:full"), attempts)
    }
  }

  @Test fun allBadFolderReturnsNull() {
    withPhotos(listOf("01_bad.jpg" to "bad")) { actual, _, attempts, _ ->
      assertNull(actual)
      assertEquals(listOf("bad:bounds"), attempts)
    }
  }

  @Test fun emptyFolderReturnsNullWithoutDecode() {
    withPhotos(emptyList()) { actual, _, attempts, _ ->
      assertNull(actual)
      assertEquals(emptyList<String>(), attempts)
    }
  }

  @Test fun nonImagesAndVideoAreSkippedBeforeValidImage() {
    withPhotos(listOf("01_note.txt" to "throws", "02_clip.mp4" to "throws", "03_good.png" to "good")) {
        actual, good, attempts, _ ->
      assertSame(good, actual)
      assertEquals(listOf("good:bounds", "good:full"), attempts)
    }
  }

  @Test fun aFolderPhotoAfterNumberSixtyGetsItsHour() {
    val files = (1..60).map { "%02d_bad.jpg".format(it) to "bad" } + ("61_good.png" to "good")
    withPhotos(files, hour = 60, onPick = { assertEquals(60, it?.index); assertEquals(61, it?.size) }) {
        actual, good, attempts, _ ->
      assertSame(good, actual)
      assertEquals("only the hour's own photo is read", listOf("good:bounds", "good:full"), attempts)
    }
  }

  @Test fun aBigFolderIsListedUpToItsLimitAndOneBrokenPhotoCostsOneStep() {
    val files = (1..2001).map { "%04d.jpg".format(it) to if (it == 1501) "bad" else "good" }
    withPhotos(files, hour = 1500, onPick = { assertEquals(1501, it?.index); assertEquals(2000, it?.size) }) {
        actual, good, attempts, _ ->
      assertSame(good, actual)
      assertEquals(listOf("bad:bounds", "good:bounds", "good:full"), attempts)
    }
  }

  @Test fun aFolderOfUnreadablePhotosIsGivenUpAfterSixtyTries() {
    withPhotos((1..100).map { "%03d.jpg".format(it) to "bad" }, hour = 70) { actual, _, attempts, _ ->
      assertNull(actual)
      assertEquals(List(60) { "bad:bounds" }, attempts)
    }
  }

  @Test fun aSinglePhotoStaysEveryHour() {
    withPhotos(listOf("only.jpg" to "good"), hour = 61, onPick = { assertEquals(0, it?.index); assertEquals(1, it?.size) }) {
        actual, good, _, _ -> assertSame(good, actual)
    }
  }

  @Test fun aSharedAlbumPhotoAfterNumberSixtyGetsItsHourWithoutAnotherRequest() {
    val names = (1..61).map { "https://lh3.googleusercontent.com/pw/photo$it" }
    val page = "<title>Trip - Google Photos</title>\n" + names.joinToString("\n") { "$it=w400-h300-no" }
    // The 61st photo is already on the device, so any download would show up as an extra request.
    val files = temporary.newFolder()
    val url = names.last() + "=w1920-h1920-no"
    val hash = MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
    File(files, MediaCache.DIR).apply { mkdirs() }.resolve("$hash.jpg").writeText("good")
    val context = Mockito.mock(Context::class.java)
    Mockito.`when`(context.filesDir).thenReturn(files)
    val settings = ScreensaverConfig.Settings(
        source = ScreensaverConfig.SOURCE_URL, albumUrl = "https://photos.app.goo.gl/fixture")
    var requests = 0
    Mockito.mockStatic(Class.forName("com.immortal.launcher.PhotoSourceWorkKt")) { call ->
      check(call.method.name == "openPhotoSourceConnection") { call.method.name }
      requests++
      Page(call.arguments[0] as URL, page)
    }.use {
      load(context, settings, hour = 60) { pick, good, attempts ->
        assertSame(good, pick?.bitmap)
        assertEquals(60, pick?.index)
        assertEquals(61, pick?.size)
        assertEquals(listOf("good:bounds", "good:full"), attempts)
      }
    }
    assertEquals("the share link and the album page, as before", 2, requests)
  }

  private class Page(url: URL, private val body: String) : HttpURLConnection(url) {
    override fun getInputStream() = ByteArrayInputStream(body.toByteArray())
    override fun getContentLengthLong() = -1L
    override fun getResponseCode() = 200
    override fun getHeaderField(name: String): String? = null
    override fun connect() {}
    override fun disconnect() {}
    override fun usingProxy() = false
  }

  // Home UX #3: the hour picks which photo the step starts at; a broken one falls through to the next.
  @Test fun theHourChoosesThePhotoAndABrokenOneFallsThroughToTheNext() {
    withPhotos(listOf("01_good.png" to "good", "02_bad.jpg" to "bad", "03_late.png" to "good"), hour = 1) { actual, good, attempts, _ ->
      assertSame(good, actual)
      assertEquals(listOf("bad:bounds", "good:bounds", "good:full"), attempts)
    }
  }

  @Test fun thePickSaysWhereItSits() {
    withPick(listOf("01_good.png" to "good", "02_good.png" to "good"), hour = 3) { pick, folder ->
      assertEquals(1, pick?.index)
      assertEquals(2, pick?.size)
      assertEquals(folder.name, pick?.sourceName)
    }
  }

  @Test fun aPhotoWithoutADateNeverShowsTheDayItsFileWasCopied() {
    withPick(listOf("01_good.png" to "good")) { pick, folder ->
      assertTrue("the file does have a date", File(folder, "01_good.png").lastModified() > 0L)
      assertNotNull(pick)
      assertNull(pick?.takenMs)
      assertNull(HomePhotoMemory.dateLine(pick?.takenMs, System.currentTimeMillis()))
    }
  }

  @Test fun aPhotoThatKnowsItsDateStillShowsIt() {
    withPick(listOf("01_good.png" to "good"), taken = "2019:07:04 12:00:00") { pick, _ ->
      assertEquals("Thursday, July 4, 2019",
          HomePhotoMemory.dateLine(pick?.takenMs, System.currentTimeMillis(), locale = Locale.US))
    }
  }

  @Test fun aPhotoThatOnlyKnowsWhenItWasEditedShowsNoDate() {
    withPick(listOf("01_good.png" to "good"), edited = "2021:05:05 12:00:00") { pick, _ ->
      assertNotNull(pick)
      assertNull(pick?.takenMs)
    }
  }

  private fun withPick(files: List<Pair<String, String>>, hour: Long = 0L, taken: String? = null, edited: String? = null,
      check: (HomePhotoPick?, File) -> Unit) {
    var pick: HomePhotoPick? = null
    withPhotos(files, hour, taken, edited, onPick = { pick = it }) { _, _, _, folder -> check(pick, folder) }
  }

  private fun withPhotos(
      files: List<Pair<String, String>>,
      hour: Long = 0L,
      taken: String? = null,
      edited: String? = null,
      onPick: (HomePhotoPick?) -> Unit = {},
      check: (Bitmap?, Bitmap, List<String>, File) -> Unit,
  ) {
    val folder = temporary.newFolder()
    files.forEach { (name, marker) -> File(folder, name).writeText(marker) }
    val settings = ScreensaverConfig.Settings(
        source = ScreensaverConfig.SOURCE_FOLDER, folderPath = folder.path)
    load(Mockito.mock(Context::class.java), settings, hour, taken, edited) { pick, good, attempts ->
      onPick(pick)
      check(pick?.bitmap, good, attempts, folder)
    }
  }

  /** Runs the real loader for [settings]; each photo's text says how the substituted decoder treats it. */
  private fun load(context: Context, settings: ScreensaverConfig.Settings, hour: Long, taken: String? = null,
      edited: String? = null,
      check: (HomePhotoPick?, Bitmap, List<String>) -> Unit) {
    val good = Mockito.mock(Bitmap::class.java)
    val attempts = mutableListOf<String>()
    // Options and Matrix constructors are Android stubs on the host. No transform is selected.
    Mockito.mockStatic(android.util.Log::class.java).use {
      Mockito.mockConstruction(BitmapFactory.Options::class.java).use {
        Mockito.mockConstruction(Matrix::class.java).use {
          Mockito.mockConstruction(ExifInterface::class.java) { exif, _ ->
            Mockito.`when`(exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL))
                .thenReturn(ExifInterface.ORIENTATION_NORMAL)
            Mockito.`when`(exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)).thenReturn(taken)
            Mockito.`when`(exif.getAttribute(ExifInterface.TAG_DATETIME)).thenReturn(edited)
          }.use {
            Mockito.mockStatic(BitmapFactory::class.java).use { decoding ->
              decoding.`when`<Bitmap> {
                BitmapFactory.decodeStream(Mockito.any(InputStream::class.java),
                    Mockito.isNull<Rect>(), Mockito.any(BitmapFactory.Options::class.java))
              }.thenAnswer { call ->
                val stream = call.getArgument<InputStream>(0)
                val options = call.getArgument<BitmapFactory.Options>(2)
                val marker = stream.bufferedReader().readText()
                val pass = if (options.inJustDecodeBounds) "bounds" else "full"
                attempts.add(marker + ":" + pass)
                if (marker == "throws") throw IOException("Generated decoder failure")
                options.outWidth = if (marker == "bad") -1 else 320
                options.outHeight = if (marker == "bad") -1 else 240
                when {
                  options.inJustDecodeBounds -> null
                  marker == "full-null" -> null
                  marker == "good" -> good
                  else -> throw AssertionError("Unexpected generated photo marker: " + marker)
                }
              }
              val loader = Class.forName("com.immortal.launcher.ApprovedHomePhotoKt")
                  .getDeclaredMethod("loadApprovedHomePhoto", Context::class.java,
                      ScreensaverConfig.Settings::class.java, java.lang.Long.TYPE).apply { isAccessible = true }
              val pick = loader.invoke(null, context, settings, hour) as HomePhotoPick?
              check(pick, good, attempts.toList())
            }
          }
        }
      }
    }
  }
}
