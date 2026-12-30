/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation
import com.hierynomus.smbj.share.DiskShare
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** A library bigger than the frame takes shows another part each day, and the same part all day. */
class PhotoTurnsTest {
  private val today = 20_000L

  private fun library(size: Int): List<String> = (0 until size).map { "/photos/${it / 100}/IMG_$it.jpg" }

  private fun chosen(photos: List<String>, day: Long = today): List<String> =
      PhotoTurns.choose(photos, PhotoTurns.FOLDER_PHOTOS, day) { it }

  @Test fun aLibraryThatFitsIsTakenWholeAndInOrder() {
    for (size in listOf(0, 1999, 2000)) assertEquals(library(size), chosen(library(size)))
    assertEquals(emptyList<String>(), PhotoTurns.choose(library(3), 0, today) { it })
  }

  @Test fun aBigLibraryGivesTheSamePhotosAllDayInItsOwnOrder() {
    val photos = library(5000)
    val first = chosen(photos)
    assertEquals(2000, first.size)
    assertEquals(first, chosen(photos))
    val picked = first.toHashSet()
    assertEquals(photos.filter { it in picked }, first)
    assertTrue("not just the first ones", first.any { it !in photos.take(2000) })
  }

  @Test fun aNewPhotoChangesAtMostOneOther() {
    val before = chosen(library(5000)).toSet()
    for (n in 0 until 20) {
      val after = chosen(library(5000) + "/photos/new_$n.jpg").toSet()
      assertTrue((before - after).size <= 1 && (after - before).size <= 1)
    }
  }

  @Test fun tomorrowBringsOthersAndAMonthNearlyAll() {
    val photos = library(5000)
    val kept = chosen(photos).toSet().intersect(chosen(photos, today + 1).toSet()).size
    assertTrue("$kept of 2000 stayed", kept in 600..1000)
    val seen = HashSet<String>()
    for (day in today until today + 30) seen += chosen(photos, day)
    assertTrue("${seen.size} of 5000", seen.size > 4950)
  }

  @Test fun pagesGoRoundOneADay() {
    assertEquals(setOf(2), (0L..5L).map { PhotoTurns.page(it, 2, 2) }.toSet())
    val week = (today until today + 6).map { PhotoTurns.page(it, 2, 7) }
    assertEquals((2..7).toList(), week.sorted())
    assertEquals(week.first(), PhotoTurns.page(today + 6, 2, 7))
    assertTrue(PhotoTurns.page(-1, 2, 7) in 2..7)
  }

  @Test fun theLastPageIsFoundWithFewQuestions() {
    for (last in 2..100) {
      var asked = 0
      assertEquals(last, PhotoTurns.lastPage(2) { asked++; it <= last })
      assertTrue("$asked questions for $last", asked <= 13)
    }
    assertEquals("stops at the limit", 100, PhotoTurns.lastPage(2) { true })
  }

  private fun folder(files: Int, block: (File) -> Unit) {
    val dir = Files.createTempDirectory("photo-turns").toFile()
    try {
      repeat(files) { File(dir, "p%05d.jpg".format(it)).writeText("x") }
      Mockito.mockStatic(android.util.Log::class.java).use { block(dir) }
    } finally { dir.deleteRecursively() }
  }

  @Test fun theFrameReadsPastTheFirstTwoThousandFilesOfAFolder() = folder(2100) { dir ->
    val listing = PhotoSourceListing.list(PhotoFrameSource.Folder(dir.path, includeVideo = false, shuffle = false))!!
    val names = listing.items.map { File(it.path).name }
    assertEquals(2000, names.size)
    assertEquals("path order", names.sorted(), names)
    assertTrue("a photo after number 2000", names.last() >= "p02000.jpg")
    assertTrue(listing.complete)
  }

  @Test fun aFolderTakesTurnsButAnExplicitLimitStillMeansTheFirstOnes() = folder(9) { dir ->
    fun day(day: Long): List<String> =
        LocalMedia.enumerateInTurns(dir.path, includeVideo = false, day = day, max = 3).map { File(it.path).name }
    assertEquals(day(today), day(today))
    assertEquals(9, (today until today + 60).flatMap { day(it) }.toSet().size)
    assertEquals(listOf("p00000.jpg", "p00001.jpg", "p00002.jpg"),
        LocalMedia.enumerate(dir.path, includeVideo = false, max = 3).map { File(it.path).name })
  }

  @Test fun aWalkSaysWhenALimitLeftSomethingUnread() = folder(4) { dir ->
    fun cut(maxScan: Int): Boolean {
      var cut = false
      LocalMedia.enumerate(dir.path, includeVideo = false, maxScan = maxScan, onCut = { cut = true })
      return cut
    }
    assertTrue(cut(3))
    assertFalse(cut(4))
  }

  private fun entry(name: String): FileIdBothDirectoryInformation =
      Mockito.mock(FileIdBothDirectoryInformation::class.java).also { Mockito.`when`(it.fileName).thenReturn(name) }

  @Test fun aNetworkShareTakesTurnsToo() {
    val entries = (0 until 9).map { entry("p$it.jpg") }
    val share = Mockito.mock(DiskShare::class.java)
    Mockito.`when`(share.list("")).thenReturn(entries)
    val source = SmbSource("unused-host", "photos", "", "unused-user", "unused-password")
    SmbSource::class.java.getDeclaredField("share").apply { isAccessible = true }.set(source, share)
    Mockito.mockStatic(android.util.Log::class.java).use {
      val all = (0 until 9).map { "p$it.jpg" }
      assertEquals("fits", all, source.listInTurnsOrNull(today, max = 9))
      val some = source.listInTurnsOrNull(today, max = 3)!!
      assertEquals(3, some.size)
      assertEquals(some, source.listInTurnsOrNull(today, max = 3))
      assertEquals(all.toSet(), (today until today + 60).flatMap { source.listInTurnsOrNull(it, max = 3)!! }.toSet())
      assertEquals("the photo card's own limit", all.take(3), source.listImages(cap = 3))
    }
  }

  /** An Immich library of [photos], newest first, as `POST /api/search/metadata` pages it; [broken] answers 500. */
  private fun immich(photos: Int, broken: (Int, Int) -> Boolean = { _, _ -> false },
      block: (String, List<Pair<Int, Int>>) -> Unit) {
    val requests = CopyOnWriteArrayList<Pair<Int, Int>>()
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/api/search/metadata") { exchange ->
      try {
        val asked = JSONObject(exchange.requestBody.readBytes().toString(Charsets.UTF_8))
        val size = asked.getInt("size")
        val page = asked.getInt("page")
        requests += size to page
        val from = (page - 1) * size
        val items = JSONArray()
        for (i in from until minOf(from + size, photos)) items.put(JSONObject().put("id", "a$i").put("type", "IMAGE"))
        val next: Any = if (from + size < photos) "${page + 1}" else JSONObject.NULL
        val body = JSONObject().put("assets", JSONObject().put("items", items).put("nextPage", next)).toString().toByteArray()
        exchange.sendResponseHeaders(if (broken(size, page)) 500 else 200, body.size.toLong())
        exchange.responseBody.write(body)
      } finally { exchange.close() }
    }
    server.start()
    try {
      Mockito.mockStatic(android.util.Log::class.java).use { block("http://127.0.0.1:${server.address.port}", requests) }
    } finally { server.stop(0) }
  }

  private fun numbers(media: List<ImmichSource.Media>?): List<Int> =
      media!!.map { it.url.substringAfter("/assets/a").substringBefore('/').toInt() }

  @Test fun anImmichLibraryOfOnePageIsReadAsBefore() = immich(1000) { base, requests ->
    assertEquals((0 until 1000).toList(), numbers(ImmichSource.listInTurns(base, "k", null, day = today)))
    assertEquals(listOf(1000 to 1), requests)
  }

  @Test fun anImmichLibraryOfTwoPagesIsAlwaysWhole() = immich(1500) { base, _ ->
    for (day in today..today + 1)
        assertEquals((0 until 1500).toList(), numbers(ImmichSource.listInTurns(base, "k", null, day = day)))
  }

  @Test fun aBiggerImmichLibraryAddsAnotherPageEachDay() = immich(6500) { base, requests ->
    val first = (0 until 1000).toList()
    val pages = (today until today + 6).map { day ->
      val list = numbers(ImmichSource.listInTurns(base, "k", null, day = day))
      assertEquals(first, list.take(1000))
      assertEquals(list, numbers(ImmichSource.listInTurns(base, "k", null, day = day)))
      list.drop(1000)
    }
    assertEquals("all of it in six days", (1000 until 6500).toList(), pages.flatten().sorted())
    assertNotEquals(pages[0], pages[1])
    assertEquals("whole pages per read", 24, requests.count { it.first == 1000 })
  }

  @Test fun aPageThatFailsLeavesTheFirstPhotosAndSaysSo() {
    val pageFails: (Int, Int) -> Boolean = { size, page -> size == 1000 && page > 1 }
    val countFails: (Int, Int) -> Boolean = { size, _ -> size == 1 }
    for (broken in listOf(pageFails, countFails)) immich(6500, broken) { base, _ ->
      var skipped = 0
      assertEquals((0 until 1000).toList(),
          numbers(ImmichSource.listInTurns(base, "k", null, day = today, onSkipped = { skipped++ })))
      assertEquals(1, skipped)
    }
  }
}
