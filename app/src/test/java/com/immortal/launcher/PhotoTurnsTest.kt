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

  @Test fun tomorrowBringsOthersAndARoundBringsAll() {
    val photos = library(5000)
    for (day in today until today + 5) {
      val kept = chosen(photos, day).toSet().intersect(chosen(photos, day + 1).toSet()).size
      assertTrue("$kept of 2000 stayed", kept <= 501)
    }
    assertEquals(photos.toSet(), (today until today + 5).flatMap { chosen(photos, it) }.toSet())
  }

  /** What a web style holds on [day], from a walk of the whole library. */
  private fun webStyle(photos: List<String>, day: Long): List<String> =
      PhotoTurns.inTurn(chosen(photos, day), PhotoFrameDeck.ENGINE_MAX_PHOTOS, day) { it }

  private fun neverShown(photos: List<String>, days: Iterable<Long>, of: (List<String>, Long) -> List<String>): Int =
      (photos.toSet() - days.flatMap { of(photos, it) }.toSet()).size

  @Test fun everyOneOfTwentyThousandGetsItsTurn() {
    val photos = library(PhotoTurns.WALK_LIMIT)
    assertEquals("the frame, in 13 days", 0, neverShown(photos, today until today + 13, ::chosen))
    assertEquals("a web style, in 143", 0, neverShown(photos, today until today + 143, ::webStyle))
  }

  @Test fun noWeekdayHasPhotosOfItsOwn() {
    for (size in listOf(301, 600, 1500, 1801, 1999, 2000)) for (step in listOf(2, 7, 14)) {
      val photos = library(size)
      assertEquals("$size photos, every $step days", 0, neverShown(photos, List(11) { today + it * step }, ::webStyle))
    }
    for (size in listOf(2001, 9000, 14_000)) for (step in listOf(2, 7)) {
      val photos = library(size)
      assertEquals("$size photos, every $step days", 0, neverShown(photos, List(13) { today + it * step }, ::chosen))
    }
    val saturdays = neverShown(library(6000), List(5 * 11) { today + it * 7L }, ::webStyle)
    assertEquals("a big library on Saturdays only", 0, saturdays)
  }

  @Test fun aRunningWebStyleHoldsTheDaysPartOfABigLibrary() {
    val photos = library(6000)
    fun listing(day: Long) = PhotoListing(chosen(photos, day).map { MediaItem(it, false) }, day = day, limit = 2000)
    // A start shows the first photos it finds, until the whole library is read.
    val first = photos.take(2000)
    var deck = PhotoListRefresh.EngineDeck(first.take(300), first.toSet())
    for (day in today until today + 12) repeat(2) {
      val u = PhotoListRefresh.engineUpdate(deck, listing(day), url = { it.path }, today = day,
          select = { items -> PhotoFrameDeck.EnginePool(items.map { it.path }, HashMap()) })!!
      deck = u.deck(u.front.urls + deck.pool.filterNot { it in u.removed } + u.back.urls)
      assertEquals("day $day", webStyle(photos, day).toSet(), deck.pool.toSet())
      assertEquals(300, deck.pool.size)
    }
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
    assertEquals(2000, listing.limit)
    assertTrue("a choice of a day", listing.day != null)
  }

  private fun deck(names: Iterable<Int>): List<MediaItem> = names.map { MediaItem("p$it", false) }

  @Test fun aFolderThatIsNeverReadableDoesNotGrowTheDeckEveryDay() {
    val readable = (0 until 5000).map { MediaItem("/photos/$it.jpg", false) }
    var shown = readable.take(2000)
    var day: Long? = null
    for (now in today until today + 30) repeat(3) {
      val fresh = PhotoListing(PhotoTurns.choose(readable, 2000, now) { it.path }, complete = false, day = now, limit = 2000)
      shown = PhotoListRefresh.merged(shown, fresh, shuffle = true, day = day) ?: shown
      day = now
      assertEquals("the photos of the day only", fresh.items.toSet(), shown.toSet())
    }
  }

  @Test fun anIncompleteReadKeepsMissingPhotosOfTheDayOnlyWhileThereIsRoom() {
    fun merge(fresh: PhotoListing, day: Long?): List<MediaItem>? =
        PhotoListRefresh.merged(deck(0..4), fresh, shuffle = false, pinned = setOf("p4"), day = day)
    val partial = PhotoListing(deck(10..12), complete = false, day = today, limit = 5)
    assertEquals("two places left; the phone's photo is extra", deck(listOf(10, 11, 12, 0, 1, 4)), merge(partial, today))
    assertEquals("another day", deck(listOf(10, 11, 12, 4)), merge(partial, today - 1))
    assertEquals("the first photos of the start", deck(listOf(10, 11, 12, 4)), merge(partial, null))
    assertEquals("a small library has no days", deck(listOf(10, 11, 12, 0, 1, 4)), merge(partial.copy(day = null), null))
  }

  @Test fun theEngineDropsAnotherDaysPhotosToo() {
    fun update(deckDay: Long?): PhotoListRefresh.EngineUpdate =
        PhotoListRefresh.engineUpdate(PhotoListRefresh.EngineDeck(listOf("p0", "p1"), setOf("p0", "p1"), day = deckDay),
            PhotoListing(deck(1..2), complete = false, day = today), url = { it.path },
            select = { items -> PhotoFrameDeck.EnginePool(items.map { it.path }, HashMap()) })!!
    assertEquals(emptyList<String>(), update(today).removed)
    val next = update(today - 1)
    assertEquals(listOf("p0"), next.removed)
    assertEquals(setOf("p1", "p2"), next.known)
    assertEquals("the deck remembers its day", today, next.deck(listOf("p1", "p2")).day)
  }

  private fun frame(settings: Map<String, Any?>, block: (PhotoFrameGoldenRig) -> Unit) {
    val rig = PhotoFrameGoldenRig(mapOf("mode" to ScreensaverConfig.MODE_SMART, "interval_sec" to 3600, "album_refresh_min" to 60))
    try {
      rig.reconfigure(settings)
      rig.create(); rig.buildQuietly(); rig.start(); rig.deliver()
      block(rig)
    } finally { rig.close() }
  }

  private val sixMinutes = 6 * 60_000L

  private fun startedOnFolder(files: Int, video: String? = null, block: (PhotoFrameGoldenRig, File) -> Unit) {
    val dir = Files.createTempDirectory("photo-turns-frame").toFile()
    try {
      repeat(files) { File(dir, "p%05d.jpg".format(it)).writeText("x") }
      video?.let { File(dir, it).writeText("x") }
      frame(mapOf("source" to ScreensaverConfig.SOURCE_FOLDER, "folder_path" to dir.path, "shuffle" to false)) { rig ->
        rig.drain("io"); rig.advance(0)
        block(rig, dir)
      }
    } finally { dir.deleteRecursively() }
  }

  @Test fun aBigFolderShowsItsFirstPhotosBeforeTheWholeWalk() = startedOnFolder(2100) { rig, _ ->
    assertTrue("a photo of the folder is asked for", rig.loads.last().asset.key.contains("p00000.jpg"))
    assertEquals("the walk hasn't begun", 0, rig.discoveries.size)
    rig.deliver()
    rig.advance(sixMinutes)
    assertEquals("one early read", 1, rig.discoveries.size)
    rig.runDiscovery(); rig.advance(0)
    assertTrue(rig.out.any { it.contains("photo folder changed (2000 -> 2000)") })
    assertTrue("then the usual interval", rig.main.pending().contains(60 * 60_000L))
    rig.advance(sixMinutes)
    assertEquals(1, rig.discoveries.size)
  }

  @Test fun aSmallFolderIsNotReadTwice() = startedOnFolder(3) { rig, _ ->
    rig.deliver(); rig.advance(sixMinutes)
    assertEquals(0, rig.discoveries.size)
  }

  /** The early read of the turns, while a video plays (its turn lasts up to ten minutes). */
  private fun readTurnsDuringVideo(rig: PhotoFrameGoldenRig, change: String) {
    assertTrue("the video plays", rig.out.any { it.startsWith("SlideshowVideoView1.setVideo") })
    val from = rig.out.size
    rig.advance(sixMinutes); rig.runDiscovery(); rig.advance(0)
    val since = rig.out.drop(from)
    assertTrue("the list changed", since.any { it.contains(change) })
    assertTrue("the video goes on", since.none { it.startsWith("SlideshowVideoView1.stopPlayback") })
  }

  @Test fun aPlayingVideoOutsideTheTurnsOfTheDayPlaysOn() = startedOnFolder(2100, video = "a.mp4") { rig, dir ->
    File(dir, "a.mp4").delete()
    readTurnsDuringVideo(rig, "photo folder changed (2000 -> 2001)")
    rig.next(); rig.deliver()
    assertTrue("the next photo ends it", rig.out.any { it.startsWith("SlideshowVideoView1.stopPlayback") })
    rig.advance(60 * 60_000L); rig.runDiscovery(); rig.advance(0)
    assertTrue("then it leaves the list", rig.out.any { it.contains("photo folder changed (2001 -> 2000)") })
  }

  @Test fun aPlayingImmichVideoOutsideTheTurnsOfTheDayPlaysOn() = immichServer(1500) { base, _ ->
    frame(mapOf("source" to ScreensaverConfig.SOURCE_IMMICH, "immich_url" to base, "immich_key" to "k1", "shuffle" to false)) { rig ->
      rig.discover((0 until 1000).map { ImmichSource.Media("https://immich.test/$it", isVideo = it == 0) })
      rig.advance(0)
      readTurnsDuringVideo(rig, "photo source changed (1000 -> 1501)")
    }
  }

  @Test fun immichShowsItsFirstPageBeforeItLooksForMore() {
    val immich = mapOf<String, Any?>("source" to ScreensaverConfig.SOURCE_IMMICH, "immich_url" to "https://immich.test", "immich_key" to "k1")
    for ((photos, reads) in listOf(999 to 1, 1000 to 2)) frame(immich) { rig ->
      rig.discover((0 until photos).map { ImmichSource.Media("https://immich.test/$it", false) })
      rig.advance(0)
      assertTrue(rig.loads.last().asset.key.contains("https://immich.test/"))
      assertEquals(1, rig.discoveries.size)
      rig.deliver(); rig.advance(sixMinutes)
      assertEquals("$photos photos", reads, rig.discoveries.size)
    }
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
  private fun immichServer(photos: Int, broken: (Int, Int) -> Boolean = { _, _ -> false },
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
      block("http://127.0.0.1:${server.address.port}", requests)
    } finally { server.stop(0) }
  }

  private fun immich(photos: Int, broken: (Int, Int) -> Boolean = { _, _ -> false },
      block: (String, List<Pair<Int, Int>>) -> Unit): Unit = immichServer(photos, broken) { base, requests ->
    Mockito.mockStatic(android.util.Log::class.java).use { block(base, requests) }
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
