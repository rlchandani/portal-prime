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
import org.junit.Test
import org.mockito.Mockito

/** An always-on frame picks up photos added to or removed from Folder, Immich, WebDAV and SMB sources. */
class PhotoListRefreshTest {
  private fun photos(vararg names: String) = names.map { MediaItem(it, false) }

  @Test fun aFailedEmptyOrUnchangedReadKeepsTheDeck() {
    val deck = photos("c", "a", "b")
    assertNull(PhotoListRefresh.merged(deck, null, shuffle = true))
    assertNull(PhotoListRefresh.merged(deck, PhotoListing(emptyList()), shuffle = true))
    assertNull("same set, shuffled deck", PhotoListRefresh.merged(deck, PhotoListing(photos("a", "b", "c")), shuffle = true))
    assertNull(PhotoListRefresh.merged(deck, PhotoListing(deck), shuffle = false))
  }

  @Test fun aShuffledDeckKeepsItsOrderAndShowsNewPhotosNext() {
    fun merge(shown: Int) = PhotoListRefresh.merged(photos("c", "a", "b", "d"),
        PhotoListing(photos("a", "b", "d", "new")), shuffle = true, shown = shown) { it }
    assertEquals("after the photo on screen", photos("a", "new", "b", "d"), merge(shown = 1))
    assertEquals("the one on screen was deleted", photos("new", "a", "b", "d"), merge(shown = 0))
    assertEquals("nothing shown yet", photos("new", "a", "b", "d"), merge(shown = -1))
  }

  private fun select(items: List<MediaItem>) =
      PhotoFrameDeck.EnginePool(items.map { it.path }.filterNot { it.startsWith("junk") }, HashMap())

  private fun update(deck: PhotoListRefresh.EngineDeck, fresh: PhotoListing?, cap: Int = 300) =
      PhotoListRefresh.engineUpdate(deck, fresh, url = { it.path }, select = ::select, cap = cap, shuffler = { it })

  private fun deck(vararg pool: String, spare: List<String> = emptyList(), junk: Set<String> = emptySet()) =
      PhotoListRefresh.EngineDeck(pool.toList(), pool.toSet() + spare + junk, junk)

  @Test fun aNewPhotoReachesTheEngineEvenWhenItsPoolIsFull() {
    val u = update(deck("a", "b", spare = listOf("spare")), PhotoListing(photos("a", "b", "spare", "new")), cap = 2)!!
    assertEquals(listOf("new"), u.front.urls)
    assertTrue(u.back.urls.isEmpty() && u.removed.isEmpty())
  }

  @Test fun aChangeOutsideTheEnginesPoolLeavesItAlone() {
    val gone = update(deck("a", spare = listOf("spare")), PhotoListing(photos("a")), cap = 1)!!
    assertFalse(gone.changed)
    assertEquals(setOf("a"), gone.known)
    val thumbnail = update(deck("a"), PhotoListing(photos("a", "junk")))!!
    assertFalse(thumbnail.changed)
    assertEquals("measured once", setOf("junk"), thumbnail.junk)
  }

  @Test fun aPoolWithRoomIsFilledFromTheFolder() {
    val u = update(deck("a", "b", spare = listOf("spare")), PhotoListing(photos("b", "junk", "spare")), cap = 2)!!
    assertEquals(listOf("a"), u.removed)
    assertEquals(listOf("spare"), u.back.urls)
    val short = update(deck("a", spare = listOf("b")), PhotoListing(photos("a", "b")), cap = 2)!!
    assertEquals("nothing was deleted, but there is room", listOf("b"), short.back.urls)
  }

  @Test fun theEngineKeepsItsPhotosWhenTheReadFailedOrOnlyAddsWhenItWasPartial() {
    assertNull(update(deck("a"), null))
    assertNull(update(deck("a"), PhotoListing(emptyList())))
    assertNull("nothing usable left", update(deck("a"), PhotoListing(photos("junk"))))
    val partial = update(deck("a"), PhotoListing(photos("new"), complete = false))!!
    assertTrue(partial.removed.isEmpty())
    assertEquals(setOf("a", "new"), partial.known)
  }

  @Test fun thePagesAnswerIsTheDeckAndAnythingElseMeansItTookNothing() {
    val photos = listOf("a", "b", "c")
    assertEquals(listOf("c", "a"), PhotoListRefresh.pageDeck("[2,0]", photos))
    for (none in listOf(null, "null", "false", "[]", "[7]", "")) assertNull(none, PhotoListRefresh.pageDeck(none, photos))
  }

  /**
   * The model against the real page: `screensaver-photo-sequence.test.mjs` runs random folder changes through
   * scheduler.js and records each step; here the same steps must ask the page for the same changes.
   */
  @Test fun theModelAsksForWhatTheRecordedPageWasAsked() {
    val trace = org.json.JSONObject(ControlCenterEngineGoldenTest.resource("photoframe/engine_refresh_trace.json"))
    fun org.json.JSONObject.names(key: String) = getJSONArray(key).let { list -> (0 until list.length()).map { list.getString(it) } }
    var deck = trace.names("pool").let { PhotoListRefresh.EngineDeck(it, trace.names("known").toSet(), trace.names("junk").toSet()) }
    val steps = trace.getJSONArray("steps")
    assertTrue(steps.length() >= 100)
    for (i in 0 until steps.length()) {
      val step = steps.getJSONObject(i)
      val u = update(deck, PhotoListing(photos(*step.names("folder").toTypedArray())), cap = trace.getInt("cap"))
      assertEquals("step $i asks", step.getBoolean("asked"), u != null)
      if (u == null) continue
      assertEquals("step $i removed", step.names("removed"), u.removed)
      assertEquals("step $i front", step.names("front"), u.front.urls)
      assertEquals("step $i back", step.names("back"), u.back.urls)
      deck = u.deck(step.names("page"))
    }
  }

  @Test fun anEnginePhotoKeepsItsNumberWhenOthersJoin() {
    val catalog = EnginePhotoCatalog(listOf("file:///a.jpg", "file:///b.jpg"), owner = 7L)
    val before = catalog.local.urlFor("file:///b.jpg", 1400)!!
    catalog.extend(listOf("file:///new.jpg", "file:///a.jpg"))
    assertEquals(before, catalog.local.urlFor("file:///b.jpg", 1400))
    assertEquals("/b.jpg", catalog.local.resolve(before)?.first)
    assertEquals(2, catalog.indexOf("file:///new.jpg"))
    assertEquals(listOf("file:///a.jpg", "file:///b.jpg", "file:///new.jpg"), catalog.urls.toList())
    assertEquals("/new.jpg", catalog.local.resolve(catalog.local.urlFor("file:///new.jpg", 1400)!!)?.first)
  }

  @Test fun anUnshuffledDeckTakesTheSourceOrder() {
    assertEquals(photos("new", "a", "c"),
        PhotoListRefresh.merged(photos("a", "b", "c"), PhotoListing(photos("new", "a", "c")), shuffle = false))
  }

  @Test fun sharedPhotosStayAndAnIncompleteListingOnlyAdds() {
    assertEquals(photos("a", "new", "shared"), PhotoListRefresh.merged(photos("a", "shared", "gone"),
        PhotoListing(photos("a", "new")), shuffle = false, pinned = setOf("shared")))
    assertEquals(photos("a", "b", "new"), PhotoListRefresh.merged(photos("a", "b"),
        PhotoListing(photos("new"), complete = false), shuffle = true, shown = 1) { it })
  }

  @Test fun thePositionFollowsThePhotoOrItsEarlierNeighbour() {
    val old = listOf("a", "b", "c")
    assertEquals(2, PhotoListRefresh.rebase(old, 1, listOf("x", "a", "b")))
    assertEquals(0, PhotoListRefresh.rebase(old, 2, listOf("b", "x")))
    assertEquals(-1, PhotoListRefresh.rebase(old, 1, listOf("x")))
    assertEquals(-1, PhotoListRefresh.rebase(old, -1, old))
  }

  @Test fun aFolderIsReadAgainAndAMissingOneFails() {
    val dir = java.nio.file.Files.createTempDirectory("relist").toFile()
    try {
      File(dir, "a.jpg").writeText("x")
      val listing = PhotoSourceListing.list(PhotoFrameSource.Folder(dir.path, includeVideo = false, shuffle = false))!!
      assertEquals(listOf(File(dir, "a.jpg").absolutePath), listing.items.map { it.path })
      assertTrue(listing.complete)
      Mockito.mockStatic(android.util.Log::class.java).use {
        assertNull(PhotoSourceListing.list(PhotoFrameSource.Folder(File(dir, "gone").path, false, false)))
      }
    } finally { dir.deleteRecursively() }
  }

  private fun rig(mode: String, block: (PhotoFrameGoldenRig, File) -> Unit) {
    val rig = PhotoFrameGoldenRig(emptyMap())
    try {
      val folder = rig.folder("a_3000x2000.jpg", "b_3000x2000.jpg")
      rig.reconfigure(mapOf("mode" to mode, "interval_sec" to 3600, "source" to ScreensaverConfig.SOURCE_FOLDER,
          "folder_path" to folder, "album_refresh_min" to 15))
      rig.create(); rig.buildQuietly(); rig.start()
      block(rig, File(folder))
    } finally { rig.close() }
  }

  @Test fun theRunningFrameShowsAPhotoAddedToItsFolder() = rig(ScreensaverConfig.MODE_SMART) { r, folder ->
    r.deliver(); r.drain("io"); r.advance(0); r.deliver()
    assertTrue(r.loads.last().asset.key.contains("a_3000x2000"))
    File(folder, "b_3000x2000.jpg").delete()
    File(folder, "c_3000x2000.jpg").writeText("new")
    r.advance(15 * 60_000L)
    val before = r.loads.size
    r.runDiscovery(); r.advance(0)
    assertEquals("the photo on screen is not reloaded", before, r.loads.size)
    r.next()
    assertTrue(r.loads.last().asset.key, r.loads.last().asset.key.contains("c_3000x2000"))
    assertTrue("refreshes again", r.main.pending().contains(15 * 60_000L))
  }

  @Test fun theRunningFrameKeepsItsPhotosWhenTheFolderGoesAway() = rig(ScreensaverConfig.MODE_SMART) { r, folder ->
    r.deliver(); r.drain("io"); r.advance(0); r.deliver()
    folder.deleteRecursively()
    r.advance(15 * 60_000L); r.runDiscovery(); r.advance(0); r.next()
    assertTrue(r.loads.last().asset.key.contains("b_3000x2000"))
    assertTrue(r.main.pending().contains(15 * 60_000L))
  }

  @Test fun anEngineStyleNeverRestartsForAChangedFolder() = rig("kenBurns") { r, folder ->
    r.drain("io"); r.advance(0)
    File(folder, "c_3000x2000.jpg").writeText("new")
    repeat(2) { r.advance(15 * 60_000L); r.runDiscovery(); r.advance(0) }
    assertEquals(1, r.preparations.size)
    assertTrue("keeps reading", r.main.pending().contains(15 * 60_000L))
  }

  private fun emptyFolder(mode: String, block: (PhotoFrameGoldenRig, File) -> Unit) = rig(mode) { r, folder ->
    folder.listFiles()!!.forEach { it.delete() }
    block(r, folder)
  }

  @Test fun anEmptyFolderIsTriedAgainAndTakesOverFromTheBuiltInFeed() = emptyFolder(ScreensaverConfig.MODE_SMART) { r, folder ->
    r.deliver(); r.drain("io"); r.advance(0); r.deliver()
    assertTrue("built-in feed", r.loads.last().asset.key.startsWith("feed"))
    r.advance(15 * 60_000L); r.runDiscovery(); r.advance(0)
    assertTrue("still empty", r.loads.last().asset.key.startsWith("feed"))
    File(folder, "a_3000x2000.jpg").writeText("x")
    r.advance(15 * 60_000L); r.runDiscovery(); r.advance(0); r.drain("io"); r.advance(0)
    assertTrue(r.loads.last().asset.key, r.loads.last().asset.key.contains("a_3000x2000"))
    r.deliver()
    assertTrue("keeps reading", r.main.pending().any { it in 1..15 * 60_000L })
  }

  @Test fun anEngineStyleTakesOverFromTheBuiltInFeedToo() = emptyFolder("kenBurns") { r, folder ->
    r.drain("io"); r.advance(0)
    assertEquals(0, r.preparations.size)
    File(folder, "a_3000x2000.jpg").writeText("x")
    r.advance(15 * 60_000L); r.runDiscovery(); r.advance(0); r.drain("io"); r.advance(0)
    assertEquals(1, r.preparations.size)
    assertTrue(r.preparations.last()({ true }).contains("a_3000x2000"))
  }

  @Test fun aFrameThatKeepsRunningGoesOnToTheNextPhotosEachDay() {
    val folder = (0 until 25).map { MediaItem("p%02d".format(it), false) }
    fun read(deck: PhotoListRefresh.EngineDeck, day: Long?, listed: List<MediaItem> = folder) = PhotoListRefresh.engineUpdate(
        deck, PhotoListing(listed), url = { "file://" + it.path }, cap = 10, today = day, shuffler = { it },
        select = { items -> PhotoFrameDeck.EnginePool(items.map { "file://" + it.path }, HashMap()) })!!
    fun after(deck: PhotoListRefresh.EngineDeck, u: PhotoListRefresh.EngineUpdate) =
        u.deck(u.front.urls + deck.pool.filterNot { it in u.removed } + u.back.urls)
    val known = folder.map { "file://" + it.path }
    var deck = PhotoListRefresh.EngineDeck(PhotoTurns.inTurn(known, 10, 100L) { it.removePrefix("file://") }, known.toSet(), day = 100L)
    val seen = deck.pool.toHashSet()
    assertFalse("the same day", read(deck, 100L).changed)
    assertFalse("a source without turns", read(deck, null).changed)
    for (day in 101L..102L) {
      deck = after(deck, read(deck, day))
      assertEquals(10, deck.pool.toSet().size)
      assertEquals(day, deck.day)
      assertFalse("once a day", read(deck, day).changed)
      seen += deck.pool
    }
    assertEquals(known.toSet(), seen)
    val added = read(deck, 103L, folder + MediaItem("p99", false))
    assertEquals("a new photo is still shown next", "file://p99", added.front.urls.first())
    assertTrue("then the day's, where a Filmstrip sees them", added.front.urls.size > 1 && added.back.urls.isEmpty())
    assertFalse("a folder that fits", read(PhotoListRefresh.EngineDeck(known.take(8), known.take(8).toSet(), day = 100L), 101L,
        folder.take(8)).changed)
  }

  @Test fun aShuffledFrameKeepsItsPhotosOverMidnight() {
    val folder = (0 until 25).map { MediaItem("p%02d".format(it), false) }
    val drawn = folder.map { it.path }.shuffled(java.util.Random(3)).take(10)
    fun nextDay(shuffle: Boolean): PhotoListRefresh.EngineUpdate {
      val source = PhotoFrameSource.Folder("/p", includeVideo = false, shuffle = shuffle)
      val deck = PhotoListRefresh.EngineDeck(drawn, folder.map { it.path }.toSet(), day = PhotoFrameDeck.turnDay(source, 100L))
      return PhotoListRefresh.engineUpdate(deck, PhotoListing(folder), url = { it.path }, select = ::select, cap = 10,
          today = PhotoFrameDeck.turnDay(source, 101L), shuffler = { it })!!
    }
    assertFalse(nextDay(shuffle = true).changed)
    assertTrue("in order it goes on", nextDay(shuffle = false).changed)
    assertNull("an album or a share has no turns here", PhotoFrameDeck.turnDay(PhotoFrameSource.DefaultFeed, 100L))
  }
}
